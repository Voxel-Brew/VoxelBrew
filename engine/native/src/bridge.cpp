#include <jni.h>
#include <STEPControl_Writer.hxx>
#include <STEPControl_Reader.hxx>
#include <DESTEP_Parameters.hxx>
#include <sstream>
#include <limits>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepAlgoAPI_Common.hxx>
#include <BRepAlgoAPI_Fuse.hxx>
#include <BRepAlgoAPI_Splitter.hxx>
#include <BRepFilletAPI_MakeFillet.hxx>
#include <BRepFilletAPI_MakeChamfer.hxx>
#include <BRepOffsetAPI_MakeThickSolid.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <Geom_BezierCurve.hxx>
#include <Geom_BSplineCurve.hxx>
#include <TColStd_Array1OfReal.hxx>
#include <TColStd_Array1OfInteger.hxx>
#include <gp_Elips.hxx>
#include <TColgp_Array1OfPnt.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Wire.hxx>
#include <gp_Circ.hxx>
#include <BRepBuilderAPI_Copy.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepAdaptor_Curve.hxx>
#include <GCPnts_AbscissaPoint.hxx>
#include <gp_Cylinder.hxx>
#include <gp_Cone.hxx>
#include <gp_Sphere.hxx>
#include <gp_Torus.hxx>
#include <gp_Trsf.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepMesh_Context.hxx>
#include <BRepMesh_FaceDiscret.hxx>
#include <BRepMesh_MeshAlgoFactory.hxx>
#include <BRepMesh_DelaunayBaseMeshAlgo.hxx>
#include <BRepMesh_DelaunayDeflectionControlMeshAlgo.hxx>
#include <BRepMesh_DefaultRangeSplitter.hxx>
#include <OSD_Environment.hxx>
#include <BRep_Tool.hxx>
#include <Poly_Triangulation.hxx>
#include <Precision.hxx>
#include <ShapeFix_Shape.hxx>
#include <ShapeUpgrade_UnifySameDomain.hxx>
#include <BRepTools.hxx>
#include <TopoDS.hxx>
#include <TopLoc_Location.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepClass3d_SolidClassifier.hxx>
#include <BRepGProp.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_ListOfShape.hxx>
#include <TopoDS_Shape.hxx>
#include <gp_Ax2.hxx>
#include <gp_Dir.hxx>
#include <gp_Pnt.hxx>
#include <gp_Pln.hxx>
#include <gp_Vec.hxx>
#include <cmath>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>
#include <algorithm>

namespace {
constexpr const char* invalidBRepKey = "geometry.error.invalidBrep";

std::mutex registryMutex;
std::mutex stepMutex;
std::unordered_map<jlong, std::shared_ptr<const TopoDS_Shape>> registry;
jlong nextId = 1;

class PrismMeshFactory final : public BRepMesh_MeshAlgoFactory {
   public:
    Handle(IMeshTools_MeshAlgo) GetAlgo(const GeomAbs_SurfaceType type,
                                        const IMeshTools_Parameters& parameters) const override {
        // A linear sweep has no curvature along its axis. Start with the sampled
        // boundary and let OCCT refine triangles against the actual surface.
        if (type == GeomAbs_SurfaceOfExtrusion)
            return new BRepMesh_DelaunayDeflectionControlMeshAlgo<BRepMesh_DefaultRangeSplitter,
                                                                  BRepMesh_DelaunayBaseMeshAlgo>;
        return BRepMesh_MeshAlgoFactory::GetAlgo(type, parameters);
    }
};

struct LocalizedDiagnostic {
    const char* key;
};

void diagnostic(JNIEnv* env, const char* operation, const char* message) {
    if (env->ExceptionCheck()) return;
    const std::string text =
        std::string(operation) + ": " + (message ? message : "unknown kernel failure");
    jclass type = env->FindClass("dev/voxelbrew/engine/geometry/GeometryException");
    if (type) env->ThrowNew(type, text.c_str());
}

void diagnostic(JNIEnv* env, const char* operation, LocalizedDiagnostic failure) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("dev/voxelbrew/engine/geometry/GeometryException");
    if (!type) return;
    jmethodID constructor =
        env->GetMethodID(type, "<init>", "(Ljava/lang/String;Ljava/lang/String;)V");
    if (!constructor) return;
    jstring name = env->NewStringUTF(operation);
    if (!name) return;
    jstring key = env->NewStringUTF(failure.key);
    if (!key) return;
    auto exception = static_cast<jthrowable>(env->NewObject(type, constructor, name, key));
    if (exception) env->Throw(exception);
}

template <typename T, typename F>
T guarded(JNIEnv* env, const char* operation, T fallback, F action) {
    try {
        return action();
    } catch (const LocalizedDiagnostic& failure) {
        diagnostic(env, operation, failure);
    } catch (const Standard_Failure& e) {
        diagnostic(env, operation, e.GetMessageString());
    } catch (const std::exception& e) {
        diagnostic(env, operation, e.what());
    } catch (...) {
        diagnostic(env, operation, "unrecognized native failure");
    }
    return fallback;
}

std::shared_ptr<const TopoDS_Shape> lookup(jlong id) {
    std::lock_guard<std::mutex> lock(registryMutex);
    const auto entry = registry.find(id);
    if (entry == registry.end()) throw std::invalid_argument("unknown or closed solid handle");
    return entry->second;
}

TopoDS_Shape booleanShape(JNIEnv* env, const TopoDS_Shape& source, jlongArray ids,
                          BRepAlgoAPI_BooleanOperation& operation, const char* failure) {
    auto count = env->GetArrayLength(ids);
    std::vector<jlong> handles(count);
    env->GetLongArrayRegion(ids, 0, count, handles.data());
    TopTools_ListOfShape arguments, tools;
    arguments.Append(source);
    for (auto handle : handles) tools.Append(*lookup(handle));
    operation.SetArguments(arguments);
    operation.SetTools(tools);
    operation.SetNonDestructive(true);
    operation.Build();
    if (!operation.IsDone() || operation.HasErrors()) throw std::runtime_error(failure);
    operation.SimplifyResult();
    return operation.Shape();
}

jlong ownValidBRep(const TopoDS_Shape& shape) {
    int solids = 0;
    for (TopExp_Explorer it(shape, TopAbs_SOLID); it.More(); it.Next()) ++solids;
    if (solids != 1)
        throw std::runtime_error("operation must produce exactly one solid; got " +
                                 std::to_string(solids));
    auto owned = std::make_shared<const TopoDS_Shape>(shape);
    std::lock_guard<std::mutex> lock(registryMutex);
    const jlong id = nextId++;
    registry.emplace(id, std::move(owned));
    return id;
}

jlong own(const TopoDS_Shape& shape) {
    if (shape.IsNull() || !BRepCheck_Analyzer(shape).IsValid())
        throw LocalizedDiagnostic{invalidBRepKey};
    return ownValidBRep(shape);
}

void requireFinite(double value) {
    if (!std::isfinite(value)) throw std::invalid_argument("dimensions must be finite");
}
void requirePositive(double value) {
    requireFinite(value);
    if (value < 1e-6) throw std::invalid_argument("dimension must be >= 0.000001 mm");
}
Bnd_Box exactBounds(const TopoDS_Shape& shape) {
    Bnd_Box box;
    BRepBndLib::AddOptimal(shape, box, false, false);
    if (box.IsVoid() || box.IsOpen()) throw std::runtime_error("solid has no finite bounds");
    return box;
}

TopoDS_Face profileFace(JNIEnv* env, jintArray typeArray, jintArray loopArray, jintArray sizeArray,
                        jdoubleArray parameterArray, double z) {
    requireFinite(z);
    if (!typeArray || !loopArray || !sizeArray || !parameterArray)
        throw std::invalid_argument("profile arrays are required");
    const int count = env->GetArrayLength(typeArray), loopCount = env->GetArrayLength(loopArray);
    if (count < 1 || count > 4096 || loopCount < 1 || loopCount > 256 ||
        env->GetArrayLength(sizeArray) != count ||
        env->GetArrayLength(parameterArray) > count * 128)
        throw std::invalid_argument("invalid profile array sizes");
    std::vector<jint> types(count), loops(loopCount), sizes(count);
    std::vector<jdouble> parameters(env->GetArrayLength(parameterArray));
    env->GetIntArrayRegion(typeArray, 0, count, types.data());
    env->GetIntArrayRegion(loopArray, 0, loopCount, loops.data());
    env->GetIntArrayRegion(sizeArray, 0, count, sizes.data());
    env->GetDoubleArrayRegion(parameterArray, 0, static_cast<jsize>(parameters.size()),
                              parameters.data());
    if (env->ExceptionCheck()) throw std::runtime_error("could not read profile arrays");
    int total = 0;
    for (int n : loops) {
        if (n < 1 || n > count) throw std::invalid_argument("invalid profile loop size");
        total += n;
    }
    if (total != count) throw std::invalid_argument("profile loop counts do not match curves");
    int parameterCount = 0;
    for (int size : sizes) {
        if (size < 3 || size > 128) throw std::invalid_argument("invalid curve parameter count");
        parameterCount += size;
    }
    if (parameterCount != static_cast<int>(parameters.size()))
        throw std::invalid_argument("curve parameter sizes do not match");
    for (double value : parameters) requireFinite(value);
    std::vector<TopoDS_Wire> wires;
    int index = 0, offset = 0;
    for (int size : loops) {
        BRepBuilderAPI_MakeWire wire;
        for (int n = 0; n < size; ++n, ++index) {
            const int code = types[index];
            if (code == 0 || code < -7 || code > 7)
                throw std::invalid_argument("unknown profile curve type");
            const double* p = parameters.data() + offset;
            offset += sizes[index];
            const int expected[] = {0, 4, 3, 5, 8, 5, 7};
            if (std::abs(code) <= 6 && sizes[index] != expected[std::abs(code)])
                throw std::invalid_argument("invalid parameters for curve type");
            TopoDS_Edge edge;
            if (std::abs(code) == 1) {
                BRepBuilderAPI_MakeEdge builder(gp_Pnt(p[0], p[1], z), gp_Pnt(p[2], p[3], z));
                if (!builder.IsDone()) throw std::runtime_error("line edge construction failed");
                edge = builder.Edge();
            } else if (std::abs(code) == 2 || std::abs(code) == 3) {
                requirePositive(p[2]);
                gp_Circ circle(gp_Ax2(gp_Pnt(p[0], p[1], z), gp_Dir(0, 0, 1)), p[2]);
                if (std::abs(code) == 2) {
                    BRepBuilderAPI_MakeEdge builder(circle);
                    if (!builder.IsDone())
                        throw std::runtime_error("circle edge construction failed");
                    edge = builder.Edge();
                } else {
                    if (std::abs(p[4]) < 1e-6 || std::abs(p[4]) >= 2 * std::acos(-1.0))
                        throw std::invalid_argument("invalid arc sweep");
                    BRepBuilderAPI_MakeEdge builder(circle, std::min(p[3], p[3] + p[4]),
                                                    std::max(p[3], p[3] + p[4]));
                    if (!builder.IsDone()) throw std::runtime_error("arc edge construction failed");
                    edge = builder.Edge();
                    if (p[4] < 0) edge.Reverse();
                }
            } else if (std::abs(code) == 4) {
                TColgp_Array1OfPnt poles(1, 4);
                for (int i = 0; i < 4; ++i)
                    poles.SetValue(i + 1, gp_Pnt(p[2 * i], p[2 * i + 1], z));
                Handle(Geom_BezierCurve) curve = new Geom_BezierCurve(poles);
                BRepBuilderAPI_MakeEdge builder(curve);
                if (!builder.IsDone()) throw std::runtime_error("spline edge construction failed");
                edge = builder.Edge();
            } else if (std::abs(code) == 5) {
                requirePositive(p[2]);
                requirePositive(p[3]);
                double angle = p[4], major = p[2], minor = p[3];
                if (major < minor) {
                    std::swap(major, minor);
                    angle += std::acos(-1.0) / 2;
                }
                gp_Elips ellipse(gp_Ax2(gp_Pnt(p[0], p[1], z), gp_Dir(0, 0, 1),
                                        gp_Dir(std::cos(angle), std::sin(angle), 0)),
                                 major, minor);
                BRepBuilderAPI_MakeEdge builder(ellipse);
                if (!builder.IsDone()) throw std::runtime_error("ellipse edge construction failed");
                edge = builder.Edge();
            } else if (std::abs(code) == 6) {
                if (p[6] <= 0 || p[6] >= 1)
                    throw std::invalid_argument("conic rho must be between 0 and 1");
                TColgp_Array1OfPnt poles(1, 3);
                TColStd_Array1OfReal weights(1, 3);
                for (int i = 0; i < 3; ++i) {
                    poles.SetValue(i + 1, gp_Pnt(p[2 * i], p[2 * i + 1], z));
                    weights.SetValue(i + 1, i == 1 ? p[6] / (1 - p[6]) : 1);
                }
                Handle(Geom_BezierCurve) curve = new Geom_BezierCurve(poles, weights);
                BRepBuilderAPI_MakeEdge builder(curve);
                if (!builder.IsDone()) throw std::runtime_error("conic edge construction failed");
                edge = builder.Edge();
            } else {
                if ((p[0] != 3 && p[0] != 5) || p[1] < 4 || p[1] > 37 || std::floor(p[1]) != p[1])
                    throw std::invalid_argument("invalid spline degree or pole count");
                const int degree = static_cast<int>(p[0]), poleCount = static_cast<int>(p[1]);
                if ((degree != 3 && degree != 5) || p[0] != degree || p[1] != poleCount ||
                    poleCount < degree + 1 || poleCount > 37 ||
                    sizes[index] != 3 + 3 * poleCount + degree)
                    throw std::invalid_argument("invalid spline degree, poles or knots");
                TColgp_Array1OfPnt poles(1, poleCount);
                for (int i = 0; i < poleCount; ++i)
                    poles.SetValue(i + 1, gp_Pnt(p[2 + 2 * i], p[3 + 2 * i], z));
                std::vector<double> unique;
                std::vector<int> multiplicities;
                for (int i = 2 + 2 * poleCount; i < sizes[index]; ++i) {
                    if (!unique.empty() && p[i] < unique.back())
                        throw std::invalid_argument("spline knots must increase");
                    if (unique.empty() || p[i] != unique.back()) {
                        unique.push_back(p[i]);
                        multiplicities.push_back(1);
                    } else
                        ++multiplicities.back();
                }
                TColStd_Array1OfReal knots(1, static_cast<int>(unique.size()));
                TColStd_Array1OfInteger mult(1, static_cast<int>(unique.size()));
                for (int i = 0; i < static_cast<int>(unique.size()); ++i) {
                    knots.SetValue(i + 1, unique[i]);
                    mult.SetValue(i + 1, multiplicities[i]);
                }
                Handle(Geom_BSplineCurve) curve = new Geom_BSplineCurve(poles, knots, mult, degree);
                BRepBuilderAPI_MakeEdge builder(curve);
                if (!builder.IsDone())
                    throw std::runtime_error("B-spline edge construction failed");
                edge = builder.Edge();
            }
            if (code < 0) edge.Reverse();
            wire.Add(edge);
            if (!wire.IsDone())
                throw std::runtime_error(
                    "disconnected profile; constrain adjacent endpoints to be coincident");
        }
        auto result = wire.Wire();
        if (!BRep_Tool::IsClosed(result))
            throw std::runtime_error("profile boundary must be closed");
        wires.push_back(result);
    }
    BRepBuilderAPI_MakeFace face(gp_Pln(gp_Pnt(0, 0, z), gp_Dir(0, 0, 1)), wires.front(), true);
    for (size_t i = 1; i < wires.size(); ++i) face.Add(wires[i]);
    face.Build();
    if (!face.IsDone() || !BRepCheck_Analyzer(face.Face()).IsValid())
        throw std::runtime_error(
            "profile must be a valid non-self-intersecting region with interior holes");
    return face.Face();
}

TopoDS_Shape profilePrism(JNIEnv* env, jintArray types, jintArray loops, jintArray sizes,
                          jdoubleArray parameters, double z, double distance) {
    requirePositive(std::abs(distance));
    requireFinite(z + distance);
    BRepPrimAPI_MakePrism prism(profileFace(env, types, loops, sizes, parameters, z),
                                gp_Vec(0, 0, distance));
    prism.Build();
    if (!prism.IsDone()) throw std::runtime_error("profile extrusion failed");
    return prism.Shape();
}

TopoDS_Face loftBodyFace(jlong body, jint index) {
    const auto source = lookup(body);
    TopExp_Explorer it(*source, TopAbs_FACE);
    for (int i = 0; i < index && it.More(); ++i) it.Next();
    if (index < 0 || !it.More()) throw std::invalid_argument("loft face is unavailable");
    const auto face = TopoDS::Face(it.Current());
    if (BRepAdaptor_Surface(face).GetType() != GeomAbs_Plane)
        throw std::invalid_argument("loft face must be planar");
    return face;
}

gp_Trsf rigidTransform(JNIEnv* env, jdoubleArray values) {
    if (!values || env->GetArrayLength(values) != 12)
        throw std::invalid_argument("rigid transform requires 12 values");
    jdouble m[12];
    env->GetDoubleArrayRegion(values, 0, 12, m);
    if (env->ExceptionCheck()) throw std::runtime_error("could not read rigid transform");
    for (double value : m) requireFinite(value);
    gp_Trsf transform;
    transform.SetValues(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8], m[9], m[10], m[11]);
    return transform;
}

TopoDS_Shape loftLoop(const std::vector<std::vector<TopoDS_Wire>>& sections, size_t loop) {
    BRepOffsetAPI_ThruSections loft(true);
    loft.SetMutableInput(false);
    loft.CheckCompatibility(true);
    for (const auto& section : sections) loft.AddWire(section[loop]);
    loft.Build();
    if (!loft.IsDone() || loft.Shape().IsNull() || loft.Shape().ShapeType() != TopAbs_SOLID ||
        !BRepCheck_Analyzer(loft.Shape()).IsValid())
        throw std::runtime_error("could not build a valid loft through the selected sections");
    return loft.Shape();
}

gp_Pnt wireCenter(const TopoDS_Wire& wire) {
    GProp_GProps properties;
    BRepGProp::LinearProperties(wire, properties);
    return properties.CentreOfMass();
}

std::vector<gp_Pnt> holeCenters(const std::vector<TopoDS_Wire>& wires) {
    const auto origin = wireCenter(wires.front());
    std::vector<gp_Pnt> centers;
    for (size_t i = 1; i < wires.size(); ++i)
        centers.emplace_back(gp_Vec(origin, wireCenter(wires[i])).XYZ());
    return centers;
}

size_t closestHole(const gp_Pnt& center, const std::vector<gp_Pnt>& candidates) {
    size_t best = 0;
    double nearest = std::numeric_limits<double>::infinity();
    double runnerUp = nearest;
    for (size_t i = 0; i < candidates.size(); ++i) {
        const double distance = center.Distance(candidates[i]);
        if (distance < nearest) {
            runnerUp = nearest;
            nearest = distance;
            best = i;
        } else if (distance < runnerUp) {
            runnerUp = distance;
        }
    }
    if (runnerUp - nearest <= Precision::Confusion())
        throw std::invalid_argument("ambiguous loft hole correspondence between adjacent sections");
    return best;
}

void matchLoftHoles(const std::vector<TopoDS_Wire>& previous, std::vector<TopoDS_Wire>& next) {
    if (next.size() <= 2) return;
    // Compare relative positions so translating the entire next section does not swap its holes.
    // A match must be the unique nearest neighbor in both directions.
    const auto from = holeCenters(previous);
    const auto to = holeCenters(next);
    std::vector<TopoDS_Wire> ordered{next.front()};
    for (size_t i = 0; i < from.size(); ++i) {
        const auto match = closestHole(from[i], to);
        if (closestHole(to[match], from) != i)
            throw std::invalid_argument(
                "ambiguous loft hole correspondence between adjacent sections");
        ordered.push_back(next[match + 1]);
    }
    next = std::move(ordered);
}

TopoDS_Shape solidLoft(const std::vector<TopoDS_Face>& faces, bool mergeEdges) {
    std::vector<std::vector<TopoDS_Wire>> sections;
    for (const auto& source : faces) {
        const auto face = TopoDS::Face(source.Oriented(TopAbs_FORWARD));
        const auto outer = BRepTools::OuterWire(face);
        if (outer.IsNull()) throw std::runtime_error("loft section has no outside boundary");
        std::vector<TopoDS_Wire> wires{outer};
        for (TopExp_Explorer it(face, TopAbs_WIRE); it.More(); it.Next()) {
            if (!it.Current().IsSame(outer)) wires.push_back(TopoDS::Wire(it.Current()));
        }
        if (!sections.empty()) {
            if (sections.back().size() != wires.size())
                throw std::invalid_argument("loft sections must have the same number of holes");
            matchLoftHoles(sections.back(), wires);
        }
        sections.push_back(std::move(wires));
    }
    auto shape = loftLoop(sections, 0);
    for (size_t hole = 1; hole < sections.front().size(); ++hole) {
        BRepAlgoAPI_Cut cut(shape, loftLoop(sections, hole));
        if (!cut.IsDone() || cut.HasErrors())
            throw std::runtime_error("could not cut the loft hole");
        shape = cut.Shape();
    }
    TopExp_Explorer solids(shape, TopAbs_SOLID);
    if (!solids.More()) throw std::runtime_error("loft has no solid volume");
    auto solid = solids.Current();
    solids.Next();
    if (solids.More()) throw std::runtime_error("loft must result in one solid");
    if (mergeEdges) {
        ShapeUpgrade_UnifySameDomain unify(solid, true, true, true);
        unify.Build();
        solid = unify.Shape();
    }
    return solid;
}
}  // namespace

extern "C" {
JNIEXPORT jstring JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_version(JNIEnv* env,
                                                                                  jclass) {
    return env->NewStringUTF(OCC_VERSION_COMPLETE);
}

JNIEXPORT jbyteArray JNICALL
Java_dev_voxelbrew_engine_geometry_NativeKernel_step(JNIEnv* env, jclass, jlongArray handles) {
    return guarded<jbyteArray>(env, "STEP export", nullptr, [&]() -> jbyteArray {
        if (!handles || env->GetArrayLength(handles) == 0)
            throw std::invalid_argument("STEP requires at least one solid");
        std::vector<jlong> ids(env->GetArrayLength(handles));
        env->GetLongArrayRegion(handles, 0, static_cast<jsize>(ids.size()), ids.data());
        if (env->ExceptionCheck()) return nullptr;
        std::vector<std::shared_ptr<const TopoDS_Shape>> shapes;
        for (const auto id : ids) shapes.push_back(lookup(id));
        // OCCT exchange sessions use some shared initialization state.
        std::lock_guard<std::mutex> lock(stepMutex);
        STEPControl_Writer writer;
        DESTEP_Parameters params;
        params.WriteSchema = DESTEP_Parameters::WriteMode_StepSchema_AP242DIS;
        params.WriteUnit = UnitsMethods_LengthUnit_Millimeter;
        params.WriteTessellated = DESTEP_Parameters::RWMode_Tessellated_Off;
        for (size_t i = 0; i < shapes.size(); ++i) {
            auto copy = BRepBuilderAPI_Copy(*shapes[i], true, false).Shape();
            const std::string name = "body-" + std::to_string(i + 1);
            params.WriteProductName = name.c_str();
            if (writer.Transfer(copy, STEPControl_AsIs, params) != IFSelect_RetDone)
                throw std::runtime_error("could not transfer exact solid to STEP");
        }
        std::ostringstream stream;
        if (writer.WriteStream(stream) != IFSelect_RetDone)
            throw std::runtime_error("could not serialize STEP model");
        const auto encoded = stream.str();
        if (encoded.size() > static_cast<size_t>(std::numeric_limits<jsize>::max()))
            throw std::runtime_error("STEP model exceeds Java array limit");
        // Validate the produced interchange model with the STEP reader before publication.
        STEPControl_Reader reader;
        std::istringstream input(encoded);
        if (reader.ReadStream("export.step", input) != IFSelect_RetDone ||
            reader.TransferRoots() == 0)
            throw std::runtime_error("STEP verification failed");
        const auto decoded = reader.OneShape();
        if (decoded.IsNull() || !BRepCheck_Analyzer(decoded).IsValid())
            throw std::runtime_error("STEP contains invalid geometry");
        size_t solids = 0;
        for (TopExp_Explorer it(decoded, TopAbs_SOLID); it.More(); it.Next()) ++solids;
        if (solids != shapes.size()) throw std::runtime_error("STEP lost one or more solids");
        auto result = env->NewByteArray(static_cast<jsize>(encoded.size()));
        if (result)
            env->SetByteArrayRegion(result, 0, static_cast<jsize>(encoded.size()),
                                    reinterpret_cast<const jbyte*>(encoded.data()));
        return result;
    });
}
JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_rectanglePrism(
    JNIEnv* env, jclass, jdouble x, jdouble y, jdouble z, jdouble w, jdouble h, jdouble d) {
    return guarded<jlong>(env, "rectangle extrusion", 0, [&] {
        requireFinite(x);
        requireFinite(y);
        requireFinite(z);
        requirePositive(w);
        requirePositive(h);
        requirePositive(std::abs(d));
        requireFinite(x + w);
        requireFinite(y + h);
        requireFinite(z + d);
        BRepBuilderAPI_MakePolygon wire;
        wire.Add(gp_Pnt(x, y, z));
        wire.Add(gp_Pnt(x + w, y, z));
        wire.Add(gp_Pnt(x + w, y + h, z));
        wire.Add(gp_Pnt(x, y + h, z));
        wire.Close();
        if (!wire.IsDone()) throw std::runtime_error("rectangle wire construction failed");
        BRepBuilderAPI_MakeFace face(wire.Wire());
        if (!face.IsDone()) throw std::runtime_error("rectangle face construction failed");
        BRepPrimAPI_MakePrism prism(face.Face(), gp_Vec(0, 0, d));
        prism.Build();
        if (!prism.IsDone()) throw std::runtime_error("prism construction failed");
        return own(prism.Shape());
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_combine(JNIEnv* env, jclass,
                                                                                jlong id,
                                                                                jlongArray ids,
                                                                                jboolean subtract) {
    return guarded<jlong>(env, "body extrusion", 0, [&] {
        const auto source = lookup(id);
        if (env->GetArrayLength(ids) == 0)
            throw std::invalid_argument("Select at least one profile");
        BRepAlgoAPI_Fuse fuse;
        BRepAlgoAPI_Cut cut;
        BRepAlgoAPI_BooleanOperation& op = subtract
                                               ? static_cast<BRepAlgoAPI_BooleanOperation&>(cut)
                                               : static_cast<BRepAlgoAPI_BooleanOperation&>(fuse);
        auto result = booleanShape(env, *source, ids, op, "boolean extrusion failed");
        GProp_GProps before, after;
        BRepGProp::VolumeProperties(*source, before);
        BRepGProp::VolumeProperties(result, after);
        if (std::abs(after.Mass() - before.Mass()) <=
            Precision::Confusion() * Precision::Confusion() * Precision::Confusion())
            throw std::runtime_error("extrusion does not change the target body");
        return own(result);
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_join(JNIEnv* env, jclass,
                                                                             jlong id,
                                                                             jlongArray ids) {
    return guarded<jlong>(env, "join bodies", 0, [&] {
        const auto source = lookup(id);
        BRepAlgoAPI_Fuse fuse;
        return own(booleanShape(env, *source, ids, fuse, "boolean join failed"));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_intersect(JNIEnv* env,
                                                                                  jclass, jlong id,
                                                                                  jlongArray ids) {
    return guarded<jlong>(env, "intersect bodies", 0, [&] {
        const auto source = lookup(id);
        BRepAlgoAPI_Common common;
        return own(booleanShape(env, *source, ids, common, "boolean intersection failed"));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_cutThroughCircle(
    JNIEnv* env, jclass, jlong id, jdouble x, jdouble y, jdouble diameter) {
    return guarded<jlong>(env, "through-all circle cut", 0, [&] {
        requireFinite(x);
        requireFinite(y);
        requirePositive(diameter);
        const auto body = lookup(id);
        const auto box = exactBounds(*body);
        double x0, y0, z0, x1, y1, z1;
        box.Get(x0, y0, z0, x1, y1, z1);
        // Overshoot both ends so the result is independent of the original plate thickness.
        BRepPrimAPI_MakeCylinder tool(gp_Ax2(gp_Pnt(x, y, z0 - 1), gp_Dir(0, 0, 1)), diameter / 2,
                                      z1 - z0 + 2);
        TopTools_ListOfShape arguments;
        arguments.Append(*body);
        TopTools_ListOfShape tools;
        tools.Append(tool.Shape());
        BRepAlgoAPI_Cut cut;
        cut.SetArguments(arguments);
        cut.SetTools(tools);
        cut.SetRunParallel(false);
        cut.SetNonDestructive(true);
        cut.Build();
        if (!cut.IsDone() || cut.HasErrors())
            throw std::runtime_error("boolean subtraction failed");
        return own(cut.Shape());
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_circlePrism(
    JNIEnv* env, jclass, jdouble x, jdouble y, jdouble z, jdouble diameter, jdouble distance) {
    return guarded<jlong>(env, "circle extrusion", 0, [&] {
        requireFinite(x);
        requireFinite(y);
        requireFinite(z);
        requireFinite(z + distance);
        requirePositive(diameter);
        requirePositive(std::abs(distance));
        BRepPrimAPI_MakeCylinder cylinder(
            gp_Ax2(gp_Pnt(x, y, z), gp_Dir(0, 0, distance > 0 ? 1 : -1)), diameter / 2,
            std::abs(distance));
        cylinder.Build();
        if (!cylinder.IsDone()) throw std::runtime_error("cylinder construction failed");
        return own(cylinder.Shape());
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_profilePrism(
    JNIEnv* env, jclass, jintArray types, jintArray loops, jintArray sizes, jdoubleArray parameters,
    jdouble z, jdouble distance) {
    return guarded<jlong>(env, "constrained profile extrusion", 0, [&] {
        return own(profilePrism(env, types, loops, sizes, parameters, z, distance));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_loft(
    JNIEnv* env, jclass, jobjectArray types, jobjectArray loops, jobjectArray sizes,
    jobjectArray parameters, jobjectArray placements, jlongArray bodies, jintArray faceIndices,
    jboolean mergeEdges) {
    return guarded<jlong>(env, "solid loft", 0, [&] {
        int count = env->GetArrayLength(bodies);
        if (count < 2 || count > 64) throw std::invalid_argument("invalid number of loft sections");
        std::vector<jlong> sources(count);
        std::vector<jint> indices(count);
        env->GetLongArrayRegion(bodies, 0, count, sources.data());
        env->GetIntArrayRegion(faceIndices, 0, count, indices.data());
        if (env->ExceptionCheck()) throw std::runtime_error("could not read loft section IDs");
        std::vector<TopoDS_Face> sections;
        sections.reserve(count);
        for (int i = 0; i < count; ++i) {
            if (sources[i] != 0) {
                sections.push_back(loftBodyFace(sources[i], indices[i]));
                continue;
            }
            auto t = static_cast<jintArray>(env->GetObjectArrayElement(types, i));
            auto l = static_cast<jintArray>(env->GetObjectArrayElement(loops, i));
            auto s = static_cast<jintArray>(env->GetObjectArrayElement(sizes, i));
            auto p = static_cast<jdoubleArray>(env->GetObjectArrayElement(parameters, i));
            auto m = static_cast<jdoubleArray>(env->GetObjectArrayElement(placements, i));
            if (env->ExceptionCheck())
                throw std::runtime_error("could not read loft sketch section");
            auto face = profileFace(env, t, l, s, p, 0);
            BRepBuilderAPI_Transform placement(face, rigidTransform(env, m), true);
            if (!placement.IsDone())
                throw std::runtime_error("could not place loft sketch section");
            sections.push_back(TopoDS::Face(placement.Shape()));
            env->DeleteLocalRef(t);
            env->DeleteLocalRef(l);
            env->DeleteLocalRef(s);
            env->DeleteLocalRef(p);
            env->DeleteLocalRef(m);
        }
        return own(solidLoft(sections, mergeEdges));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_cutThroughProfile(
    JNIEnv* env, jclass, jlong id, jintArray types, jintArray loops, jintArray sizes,
    jdoubleArray parameters) {
    return guarded<jlong>(env, "through-all profile cut", 0, [&] {
        const auto source = lookup(id);
        double xmin, ymin, zmin, xmax, ymax, zmax;
        exactBounds(*source).Get(xmin, ymin, zmin, xmax, ymax, zmax);
        auto tool = profilePrism(env, types, loops, sizes, parameters, zmin - 1, zmax - zmin + 2);
        BRepAlgoAPI_Cut cut;
        TopTools_ListOfShape arguments, tools;
        arguments.Append(*source);
        tools.Append(tool);
        cut.SetArguments(arguments);
        cut.SetTools(tools);
        cut.SetNonDestructive(true);
        cut.Build();
        if (!cut.IsDone() || cut.HasErrors())
            throw std::runtime_error("profile subtraction failed");
        return own(cut.Shape());
    });
}

JNIEXPORT jlongArray JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_split(
    JNIEnv* env, jclass, jlong id, jdouble nx, jdouble ny, jdouble nz, jdouble offset) {
    return guarded<jlongArray>(env, "split body", nullptr, [&]() -> jlongArray {
        requireFinite(nx);
        requireFinite(ny);
        requireFinite(nz);
        requireFinite(offset);
        if (std::abs(std::hypot(std::hypot(nx, ny), nz) - 1) > 1e-9)
            throw std::invalid_argument("split plane normal must have unit length");
        const auto source = lookup(id);
        TopTools_ListOfShape arguments, tools;
        arguments.Append(*source);
        tools.Append(BRepBuilderAPI_MakeFace(
                         gp_Pln(gp_Pnt(nx * offset, ny * offset, nz * offset), gp_Dir(nx, ny, nz)))
                         .Face());
        BRepAlgoAPI_Splitter splitter;
        splitter.SetArguments(arguments);
        splitter.SetTools(tools);
        splitter.SetNonDestructive(true);
        splitter.Build();
        if (!splitter.IsDone() || splitter.HasErrors())
            throw std::runtime_error("plane split failed");
        std::vector<TopoDS_Shape> parts;
        for (TopExp_Explorer it(splitter.Shape(), TopAbs_SOLID); it.More(); it.Next())
            parts.push_back(it.Current());
        if (parts.size() != 2)
            throw std::runtime_error(parts.size() < 2 ? "plane does not intersect the body"
                                                      : "plane produces more than two solids");
        auto side = [&](const TopoDS_Shape& shape) {
            GProp_GProps props;
            BRepGProp::VolumeProperties(shape, props);
            const auto c = props.CentreOfMass();
            return nx * c.X() + ny * c.Y() + nz * c.Z() - offset;
        };
        if (side(parts[0]) > side(parts[1])) std::swap(parts[0], parts[1]);
        if (!(side(parts[0]) < -1e-7 && side(parts[1]) > 1e-7))
            throw std::runtime_error("plane does not separate two nonempty sides");
        auto result = env->NewLongArray(2);
        if (!result) return nullptr;
        jlong handles[2] = {0, 0};
        try {
            handles[0] = own(parts[0]);
            handles[1] = own(parts[1]);
            env->SetLongArrayRegion(result, 0, 2, handles);
            if (!env->ExceptionCheck()) return result;
        } catch (...) {
            std::lock_guard<std::mutex> lock(registryMutex);
            registry.erase(handles[0]);
            registry.erase(handles[1]);
            throw;
        }
        std::lock_guard<std::mutex> lock(registryMutex);
        registry.erase(handles[0]);
        registry.erase(handles[1]);
        return nullptr;
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_edgeFinish(
    JNIEnv* env, jclass, jlong id, jboolean fillet, jdouble size, jintArray selected) {
    return guarded<jlong>(env, fillet ? "fillet" : "chamfer", 0, [&] {
        requirePositive(size);
        if (!selected) throw std::invalid_argument("edge selection is missing");
        const auto source = lookup(id);
        std::vector<TopoDS_Edge> edges;
        for (TopExp_Explorer it(*source, TopAbs_EDGE); it.More(); it.Next())
            edges.push_back(TopoDS::Edge(it.Current()));
        const auto length = env->GetArrayLength(selected);
        std::vector<jint> indices(length);
        if (length) env->GetIntArrayRegion(selected, 0, length, indices.data());
        if (!length) throw std::invalid_argument("select at least one edge");
        for (auto index : indices)
            if (index < 1 || index > static_cast<int>(edges.size()))
                throw std::invalid_argument("edge index is outside source solid");
        if (fillet) {
            BRepFilletAPI_MakeFillet operation(*source);
            for (auto index : indices) operation.Add(size, edges[index - 1]);
            operation.Build();
            if (!operation.IsDone())
                throw std::runtime_error("fillet could not be built at this radius");
            const auto& result = operation.Shape();
            if (result.IsNull()) throw LocalizedDiagnostic{invalidBRepKey};
            if (BRepCheck_Analyzer(result).IsValid()) return ownValidBRep(result);

            // OCCT can leave a trimmed wire open at coincident sketch endpoints.
            // Copy before healing because the result can share subshapes with the source.
            BRepBuilderAPI_Copy copy(result);
            ShapeFix_Shape fix(copy.Shape());
            fix.SetMaxTolerance(Precision::Confusion());
            fix.Perform();
            return own(fix.Shape());
        }
        BRepFilletAPI_MakeChamfer operation(*source);
        for (auto index : indices) operation.Add(size, edges[index - 1]);
        operation.Build();
        if (!operation.IsDone())
            throw std::runtime_error("chamfer could not be built at this distance");
        return own(operation.Shape());
    });
}

JNIEXPORT jintArray JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_faceEdges(JNIEnv* env,
                                                                                      jclass,
                                                                                      jlong id) {
    return guarded<jintArray>(env, "face edges", nullptr, [&] {
        const auto source = lookup(id);
        std::vector<TopoDS_Edge> edges;
        for (TopExp_Explorer it(*source, TopAbs_EDGE); it.More(); it.Next())
            edges.push_back(TopoDS::Edge(it.Current()));
        std::vector<jint> pairs;
        jint face = 0;
        for (TopExp_Explorer it(*source, TopAbs_FACE); it.More(); it.Next(), ++face) {
            for (TopExp_Explorer edge(it.Current(), TopAbs_EDGE); edge.More(); edge.Next()) {
                for (int i = 0; i < static_cast<int>(edges.size()); ++i)
                    if (edges[i].IsSame(edge.Current())) {
                        pairs.push_back(face);
                        pairs.push_back(i + 1);
                        break;
                    }
            }
        }
        auto result = env->NewIntArray(static_cast<jsize>(pairs.size()));
        if (result && !pairs.empty())
            env->SetIntArrayRegion(result, 0, static_cast<jsize>(pairs.size()), pairs.data());
        return result;
    });
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_voxelbrew_engine_geometry_NativeKernel_edgeSamples(JNIEnv* env, jclass, jlong id) {
    return guarded<jdoubleArray>(env, "edge samples", nullptr, [&] {
        const auto source = lookup(id);
        std::vector<jdouble> samples;
        int index = 0;
        for (TopExp_Explorer it(*source, TopAbs_EDGE); it.More(); it.Next()) {
            ++index;
            BRepAdaptor_Curve curve(TopoDS::Edge(it.Current()));
            const auto first = curve.FirstParameter(), last = curve.LastParameter();
            if (!std::isfinite(first) || !std::isfinite(last)) continue;
            for (int i = 0; i <= 8; ++i) {
                const auto point = curve.Value(first + (last - first) * i / 8.0);
                samples.insert(samples.end(),
                               {static_cast<double>(index), point.X(), point.Y(), point.Z()});
            }
        }
        auto result = env->NewDoubleArray(static_cast<jsize>(samples.size()));
        if (result && !samples.empty())
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(samples.size()),
                                      samples.data());
        return result;
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_shell(JNIEnv* env, jclass,
                                                                              jlong id,
                                                                              jdouble thickness,
                                                                              jint removedFace) {
    return guarded<jlong>(env, "shell", 0, [&] {
        requirePositive(thickness);
        if (removedFace < 0) throw std::invalid_argument("face index must be nonnegative");
        const auto source = lookup(id);
        TopTools_ListOfShape openings;
        int faceIndex = 0;
        for (TopExp_Explorer it(*source, TopAbs_FACE); it.More(); it.Next()) {
            ++faceIndex;
            if (faceIndex == removedFace) openings.Append(it.Current());
        }
        if (removedFace > faceIndex)
            throw std::invalid_argument("face index is outside source solid");
        BRepOffsetAPI_MakeThickSolid operation;
        operation.MakeThickSolidByJoin(*source, openings, -thickness, 1e-5);
        operation.Build();
        if (!operation.IsDone())
            throw std::runtime_error("shell could not be built at this thickness");
        return own(operation.Shape());
    });
}

JNIEXPORT jdouble JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_volume(JNIEnv* env,
                                                                                 jclass, jlong id) {
    return guarded<jdouble>(env, "volume", 0, [&] {
        GProp_GProps properties;
        BRepGProp::VolumeProperties(*lookup(id), properties, true, false, false);
        return properties.Mass();
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_transform(
    JNIEnv* env, jclass, jlong id, jdoubleArray values) {
    return guarded<jlong>(env, "rigid transform", 0, [&] {
        BRepBuilderAPI_Transform operation(*lookup(id), rigidTransform(env, values), true);
        if (!operation.IsDone()) throw std::runtime_error("rigid transform failed");
        return own(operation.Shape());
    });
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_voxelbrew_engine_geometry_NativeKernel_planarFaces(JNIEnv* env, jclass, jlong id) {
    return guarded<jdoubleArray>(env, "planar face query", nullptr, [&]() -> jdoubleArray {
        const auto shape = lookup(id);
        std::vector<jdouble> planes;
        int index = 0;
        for (TopExp_Explorer it(*shape, TopAbs_FACE); it.More(); it.Next(), ++index) {
            const auto face = TopoDS::Face(it.Current());
            BRepAdaptor_Surface surface(face);
            if (surface.GetType() != GeomAbs_Plane) continue;
            const gp_Pln plane = surface.Plane();
            gp_Dir normal = plane.Axis().Direction();
            if (face.Orientation() == TopAbs_REVERSED) normal.Reverse();
            const auto origin = plane.Location();
            const double offset =
                normal.X() * origin.X() + normal.Y() * origin.Y() + normal.Z() * origin.Z();
            planes.insert(planes.end(),
                          {static_cast<double>(index), normal.X(), normal.Y(), normal.Z(), offset});
        }
        auto result = env->NewDoubleArray(static_cast<jsize>(planes.size()));
        if (result)
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(planes.size()), planes.data());
        return result;
    });
}

static int constructionSurfaceType(const BRepAdaptor_Surface& surface) {
    switch (surface.GetType()) {
        case GeomAbs_Plane:
            return 1;
        case GeomAbs_Cylinder:
            return 2;
        case GeomAbs_Cone:
            return 3;
        case GeomAbs_Sphere:
            return 4;
        case GeomAbs_Torus:
            return 5;
        default:
            return 0;
    }
}

static int constructionEdgeType(const BRepAdaptor_Curve& curve) {
    switch (curve.GetType()) {
        case GeomAbs_Line:
            return 6;
        case GeomAbs_Circle:
            return 7;
        default:
            return 8;
    }
}

JNIEXPORT jintArray JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_constructionInputTypes(
    JNIEnv* env, jclass, jlong id, jint topology) {
    return guarded<jintArray>(env, "construction reference types", nullptr, [&]() -> jintArray {
        if (topology < 0 || topology > 2) throw std::invalid_argument("invalid topology selection");
        const auto shape = lookup(id);
        const auto kind = topology == 0 ? TopAbs_FACE : topology == 1 ? TopAbs_EDGE : TopAbs_VERTEX;
        std::vector<jint> types;
        for (TopExp_Explorer it(*shape, kind); it.More(); it.Next()) {
            if (topology == 0)
                types.push_back(
                    constructionSurfaceType(BRepAdaptor_Surface(TopoDS::Face(it.Current()))));
            else if (topology == 1) {
                const auto edge = TopoDS::Edge(it.Current());
                types.push_back(BRep_Tool::Degenerated(edge)
                                    ? 0
                                    : constructionEdgeType(BRepAdaptor_Curve(edge)));
            } else
                types.push_back(9);
        }
        auto result = env->NewIntArray(static_cast<jsize>(types.size()));
        if (result && !types.empty())
            env->SetIntArrayRegion(result, 0, static_cast<jsize>(types.size()), types.data());
        return result;
    });
}

JNIEXPORT jdoubleArray JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_constructionInput(
    JNIEnv* env, jclass, jlong id, jint topology, jint selected, jdouble fraction) {
    return guarded<jdoubleArray>(env, "construction reference", nullptr, [&]() -> jdoubleArray {
        if (!std::isfinite(fraction) || fraction < 0 || fraction > 1)
            throw std::invalid_argument("path fraction must be in [0, 1]");
        if (topology < 0 || topology > 2 || selected < -1)
            throw std::invalid_argument("invalid topology selection");
        const auto shape = lookup(id);
        const auto kind = topology == 0 ? TopAbs_FACE : topology == 1 ? TopAbs_EDGE : TopAbs_VERTEX;
        std::vector<TopoDS_Shape> elements;
        for (TopExp_Explorer it(*shape, kind); it.More(); it.Next())
            elements.push_back(it.Current());
        std::vector<jdouble> data;
        if (selected == -1)
            data.push_back(static_cast<double>(elements.size()));
        else {
            if (selected >= static_cast<int>(elements.size()))
                throw std::invalid_argument("missing topology reference");
            int type = 9;
            double radius = 0, secondary = 0;
            gp_Pnt center, sample;
            gp_Dir axis(0, 0, 1), x(1, 0, 0), normal(0, 0, 1);
            if (topology == 2)
                center = sample = BRep_Tool::Pnt(TopoDS::Vertex(elements[selected]));
            else if (topology == 1) {
                BRepAdaptor_Curve curve(TopoDS::Edge(elements[selected]));
                const double first = curve.FirstParameter(), last = curve.LastParameter();
                double parameter = first;
                if (fraction == 1)
                    parameter = last;
                else if (fraction > 0) {
                    const double length = GCPnts_AbscissaPoint::Length(curve, first, last);
                    GCPnts_AbscissaPoint abscissa(curve, length * fraction, first);
                    if (!abscissa.IsDone())
                        throw std::runtime_error("cannot sample path by arc length");
                    parameter = abscissa.Parameter();
                }
                gp_Vec tangent;
                curve.D1(parameter, sample, tangent);
                normal = gp_Dir(tangent);
                center = sample;
                axis = normal;
                type = constructionEdgeType(curve);
                if (type == 7) {
                    const auto circle = curve.Circle();
                    center = circle.Location();
                    axis = circle.Axis().Direction();
                    x = circle.XAxis().Direction();
                }
            } else {
                const auto face = TopoDS::Face(elements[selected]);
                BRepAdaptor_Surface surface(face);
                const double u = surface.FirstUParameter() +
                                 fraction * (surface.LastUParameter() - surface.FirstUParameter());
                const double v = (surface.FirstVParameter() + surface.LastVParameter()) / 2;
                gp_Vec du, dv;
                surface.D1(u, v, sample, du, dv);
                normal = gp_Dir(du.Crossed(dv));
                if (face.Orientation() == TopAbs_REVERSED) normal.Reverse();
                gp_Ax3 frame;
                type = constructionSurfaceType(surface);
                switch (type) {
                    case 1:
                        frame = surface.Plane().Position();
                        break;
                    case 2:
                        frame = surface.Cylinder().Position();
                        radius = surface.Cylinder().Radius();
                        break;
                    case 3:
                        frame = surface.Cone().Position();
                        radius = surface.Cone().RefRadius();
                        secondary = surface.Cone().SemiAngle();
                        break;
                    case 4:
                        frame = surface.Sphere().Position();
                        radius = surface.Sphere().Radius();
                        break;
                    case 5:
                        frame = surface.Torus().Position();
                        radius = surface.Torus().MajorRadius();
                        secondary = surface.Torus().MinorRadius();
                        break;
                    default:
                        throw std::invalid_argument("construction requires an analytic surface");
                }
                center = frame.Location();
                axis = frame.Direction();
                x = frame.XDirection();
            }
            data = {static_cast<double>(type),
                    center.X(),
                    center.Y(),
                    center.Z(),
                    axis.X(),
                    axis.Y(),
                    axis.Z(),
                    x.X(),
                    x.Y(),
                    x.Z(),
                    sample.X(),
                    sample.Y(),
                    sample.Z(),
                    normal.X(),
                    normal.Y(),
                    normal.Z(),
                    radius,
                    secondary};
        }
        auto result = env->NewDoubleArray(static_cast<jsize>(data.size()));
        if (result)
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(data.size()), data.data());
        return result;
    });
}

JNIEXPORT jobject JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_tessellate(
    JNIEnv* env, jclass, jlong id, jdouble chord, jdouble angle) {
    return guarded<jobject>(env, "tessellation", nullptr, [&]() -> jobject {
        requirePositive(chord);
        requirePositive(angle);
        if (angle > 3.14159265358979323846)
            throw std::invalid_argument("angular tolerance exceeds pi");
        // Meshing attaches mutable triangulations to faces. Never mesh registry-owned topology.
        BRepBuilderAPI_Copy copy(*lookup(id), true, false);
        TopoDS_Shape shape = copy.Shape();
        Handle(BRepMesh_Context) context = new BRepMesh_Context;
        if (OSD_Environment("CSF_MeshAlgo").Value().IsEmpty())
            context->SetFaceDiscret(new BRepMesh_FaceDiscret(new PrismMeshFactory));
        BRepMesh_IncrementalMesh mesher;
        mesher.SetShape(shape);
        mesher.ChangeParameters().Deflection = chord;
        mesher.ChangeParameters().Angle = angle;
        mesher.Perform(context);
        if (!mesher.IsDone() || mesher.GetStatusFlags() != 0)
            throw std::runtime_error("meshing failed");
        std::vector<jdouble> vertices;
        std::vector<jint> indices, faces;
        jint faceIndex = 0;
        for (TopExp_Explorer it(shape, TopAbs_FACE); it.More(); it.Next(), ++faceIndex) {
            const auto face = TopoDS::Face(it.Current());
            TopLoc_Location location;
            const auto mesh = BRep_Tool::Triangulation(face, location);
            if (mesh.IsNull()) throw std::runtime_error("face has no triangulation");
            if (vertices.size() / 3 + mesh->NbNodes() > 4000000 ||
                faces.size() + mesh->NbTriangles() > 2000000)
                throw std::runtime_error(
                    "mesh exceeds safety limit; increase tessellation tolerance");
            const auto base = static_cast<jint>(vertices.size() / 3);
            for (int n = 1; n <= mesh->NbNodes(); ++n) {
                const gp_Pnt point = mesh->Node(n).Transformed(location.Transformation());
                vertices.insert(vertices.end(), {point.X(), point.Y(), point.Z()});
            }
            for (int n = 1; n <= mesh->NbTriangles(); ++n) {
                int a, b, c;
                mesh->Triangle(n).Get(a, b, c);
                if (face.Orientation() == TopAbs_REVERSED) std::swap(b, c);
                indices.insert(indices.end(), {base + a - 1, base + b - 1, base + c - 1});
                faces.push_back(faceIndex);
            }
        }
        auto points = env->NewDoubleArray(static_cast<jsize>(vertices.size()));
        if (!points) return nullptr;
        auto triangles = env->NewIntArray(static_cast<jsize>(indices.size()));
        if (!triangles) return nullptr;
        auto faceIds = env->NewIntArray(static_cast<jsize>(faces.size()));
        if (!faceIds) return nullptr;
        env->SetDoubleArrayRegion(points, 0, static_cast<jsize>(vertices.size()), vertices.data());
        env->SetIntArrayRegion(triangles, 0, static_cast<jsize>(indices.size()), indices.data());
        env->SetIntArrayRegion(faceIds, 0, static_cast<jsize>(faces.size()), faces.data());
        auto type = env->FindClass("dev/voxelbrew/api/model/mesh/MeshData");
        if (!type || env->ExceptionCheck()) return nullptr;
        auto constructor = env->GetMethodID(type, "<init>", "([D[I[I)V");
        return constructor ? env->NewObject(type, constructor, points, triangles, faceIds)
                           : nullptr;
    });
}

JNIEXPORT jdoubleArray JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_bounds(JNIEnv* env,
                                                                                      jclass,
                                                                                      jlong id) {
    return guarded<jdoubleArray>(env, "bounds", nullptr, [&] {
        double values[6];
        exactBounds(*lookup(id))
            .Get(values[0], values[1], values[2], values[3], values[4], values[5]);
        auto result = env->NewDoubleArray(6);
        if (result) env->SetDoubleArrayRegion(result, 0, 6, values);
        return result;
    });
}

JNIEXPORT jboolean JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_contains(
    JNIEnv* env, jclass, jlong id, jdouble x, jdouble y, jdouble z) {
    return guarded<jboolean>(env, "point classification", JNI_FALSE, [&] {
        requireFinite(x);
        requireFinite(y);
        requireFinite(z);
        BRepClass3d_SolidClassifier classifier(*lookup(id), gp_Pnt(x, y, z), 1e-7);
        return static_cast<jboolean>(classifier.State() == TopAbs_IN ||
                                     classifier.State() == TopAbs_ON);
    });
}

JNIEXPORT void JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_release(JNIEnv* env, jclass,
                                                                               jlong id) {
    guarded<int>(env, "release", 0, [&] {
        std::lock_guard<std::mutex> lock(registryMutex);
        registry.erase(id);
        return 0;
    });
}

JNIEXPORT jint JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_liveHandles(JNIEnv* env,
                                                                                   jclass) {
    return guarded<jint>(env, "live handle count", 0, [&] {
        std::lock_guard<std::mutex> lock(registryMutex);
        return static_cast<jint>(registry.size());
    });
}
}  // extern C
