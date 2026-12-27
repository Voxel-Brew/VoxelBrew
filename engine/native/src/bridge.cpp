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
#include <BRepOffsetAPI_MakePipeShell.hxx>
#include <BRepOffsetAPI_ThruSections.hxx>
#include <BRepTools.hxx>
#include <BRepTools_WireExplorer.hxx>
#include <BRepBndLib.hxx>
#include <BRepBuilderAPI_MakeFace.hxx>
#include <BRepBuilderAPI_MakeEdge.hxx>
#include <BRepBuilderAPI_MakeWire.hxx>
#include <BRepLib.hxx>
#include <BRepTools.hxx>
#include <BRepTools_WireExplorer.hxx>
#include <ElSLib.hxx>
#include <GeomAPI.hxx>
#include <Geom2d_BSplineCurve.hxx>
#include <Geom2d_TrimmedCurve.hxx>
#include <Geom2dConvert.hxx>
#include <Geom_CylindricalSurface.hxx>
#include <Geom_Plane.hxx>
#include <Geom_BezierCurve.hxx>
#include <Geom_BSplineCurve.hxx>
#include <TColStd_Array1OfReal.hxx>
#include <TColStd_Array1OfInteger.hxx>
#include <gp_Elips.hxx>
#include <TColgp_Array1OfPnt.hxx>
#include <TopoDS_Edge.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Vertex.hxx>
#include <TopoDS_Wire.hxx>
#include <TopTools_IndexedMapOfShape.hxx>
#include <TopExp.hxx>
#include <gp_Circ.hxx>
#include <BRepBuilderAPI_Copy.hxx>
#include <BRepBuilderAPI_Transform.hxx>
#include <BRepBuilderAPI_GTransform.hxx>
#include <GeomAPI_ProjectPointOnCurve.hxx>
#include <GeomAPI_ProjectPointOnSurf.hxx>
#include <GeomAPI_IntCS.hxx>
#include <Geom_Plane.hxx>
#include <Geom_TrimmedCurve.hxx>
#include <BRepAdaptor_Surface.hxx>
#include <BRepAdaptor_Curve.hxx>
#include <GCPnts_AbscissaPoint.hxx>
#include <gp_Cylinder.hxx>
#include <gp_Cone.hxx>
#include <gp_Sphere.hxx>
#include <gp_Torus.hxx>
#include <gp_Trsf.hxx>
#include <gp_Lin.hxx>
#include <gp_Quaternion.hxx>
#include <gp_GTrsf.hxx>
#include <BRepMesh_IncrementalMesh.hxx>
#include <BRepMesh_Context.hxx>
#include <BRepMesh_FaceDiscret.hxx>
#include <BRepMesh_MeshAlgoFactory.hxx>
#include <BRepMesh_DelaunayBaseMeshAlgo.hxx>
#include <BRepMesh_DelaunayDeflectionControlMeshAlgo.hxx>
#include <BRepMesh_DefaultRangeSplitter.hxx>
#include <IMeshData_Status.hxx>
#include <OSD_Environment.hxx>
#include <BRep_Tool.hxx>
#include <Poly_Triangulation.hxx>
#include <Precision.hxx>
#include <ShapeFix_Shape.hxx>
#include <ShapeFix_Edge.hxx>
#include <ShapeUpgrade_UnifySameDomain.hxx>
#include <TopoDS.hxx>
#include <TopLoc_Location.hxx>
#include <BRepBuilderAPI_MakePolygon.hxx>
#include <BRepCheck_Analyzer.hxx>
#include <BRepClass3d_SolidClassifier.hxx>
#include <BRepClass_FaceClassifier.hxx>
#include <BRepLProp_SLProps.hxx>
#include <BRepGProp.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRepPrimAPI_MakePrism.hxx>
#include <BRepPrimAPI_MakeRevol.hxx>
#include <Bnd_Box.hxx>
#include <GProp_GProps.hxx>
#include <Standard_Failure.hxx>
#include <Standard_Version.hxx>
#include <TopExp_Explorer.hxx>
#include <TopTools_ListOfShape.hxx>
#include <TopoDS_Shape.hxx>
#include <gp_Ax2.hxx>
#include <gp_Ax1.hxx>
#include <gp_Dir.hxx>
#include <gp_Lin.hxx>
#include <gp_Pnt.hxx>
#include <gp_Pln.hxx>
#include <gp_Vec.hxx>
#include <cmath>
#include <initializer_list>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <type_traits>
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

jlong registerShape(const TopoDS_Shape& shape) {
    auto owned = std::make_shared<const TopoDS_Shape>(shape);
    std::lock_guard<std::mutex> lock(registryMutex);
    const jlong id = nextId++;
    registry.emplace(id, std::move(owned));
    return id;
}

jlong ownValidBRep(const TopoDS_Shape& shape) {
    int solids = 0;
    for (TopExp_Explorer it(shape, TopAbs_SOLID); it.More(); it.Next()) ++solids;
    if (solids != 1)
        throw std::runtime_error("operation must produce exactly one solid; got " +
                                 std::to_string(solids));
    return registerShape(shape);
}

jlong own(const TopoDS_Shape& shape) {
    if (shape.IsNull() || !BRepCheck_Analyzer(shape).IsValid())
        throw LocalizedDiagnostic{invalidBRepKey};
    return ownValidBRep(shape);
}

TopoDS_Shape validFilletResult(const TopoDS_Shape& result) {
    if (result.IsNull()) return {};
    if (BRepCheck_Analyzer(result).IsValid()) return result;

    // OCCT can leave a trimmed wire open at coincident sketch endpoints.
    // Copy before healing because the result can share subshapes with the source.
    BRepBuilderAPI_Copy copy(result);
    ShapeFix_Shape fix(copy.Shape());
    fix.SetMaxTolerance(Precision::Confusion());
    fix.Perform();
    const auto& repaired = fix.Shape();
    return !repaired.IsNull() && BRepCheck_Analyzer(repaired).IsValid() ? repaired : TopoDS_Shape{};
}

bool buildsValidFillet(const TopoDS_Shape& source, double size,
                       std::initializer_list<TopoDS_Edge> edges) {
    try {
        BRepFilletAPI_MakeFillet probe(source);
        for (const auto& edge : edges) probe.Add(size, edge);
        probe.Build();
        return probe.IsDone() && !validFilletResult(probe.Shape()).IsNull();
    } catch (const Standard_Failure&) {
        return false;
    }
}

void diagnoseFilletCorner(const TopoDS_Shape& source, const BRepFilletAPI_MakeFillet& operation,
                          double size, const std::vector<TopoDS_Edge>& edges,
                          const std::vector<jint>& indices) {
    // Limit diagnostic rebuilds to small selections so failed previews remain responsive.
    if (indices.size() > 8) return;
    for (size_t i = 0; i < indices.size(); ++i) {
        const auto& first = edges[indices[i] - 1];
        for (size_t j = i + 1; j < indices.size(); ++j) {
            const auto& second = edges[indices[j] - 1];
            TopoDS_Vertex corner;
            if (operation.Contour(first) == operation.Contour(second) ||
                !TopExp::CommonVertex(first, second, corner) ||
                buildsValidFillet(source, size, {first, second}))
                continue;
            if (buildsValidFillet(source, size, {first}) &&
                buildsValidFillet(source, size, {second}))
                throw std::runtime_error("edges " + std::to_string(indices[i]) + " and " +
                                         std::to_string(indices[j]) +
                                         " could not be filleted together at this radius. "
                                         "Try a smaller radius.");
        }
    }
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

std::vector<TopoDS_Wire> curveWires(JNIEnv* env, jintArray typeArray, jintArray loopArray,
                                    jintArray sizeArray, jdoubleArray parameterArray, double z) {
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
        wires.push_back(wire.Wire());
    }
    return wires;
}

TopoDS_Face profileFace(const std::vector<TopoDS_Wire>& wires, double z) {
    for (const auto& wire : wires)
        if (!BRep_Tool::IsClosed(wire)) throw std::runtime_error("profile boundary must be closed");
    BRepBuilderAPI_MakeFace face(gp_Pln(gp_Pnt(0, 0, z), gp_Dir(0, 0, 1)), wires.front(), true);
    for (size_t i = 1; i < wires.size(); ++i) face.Add(wires[i]);
    face.Build();
    if (!face.IsDone() || !BRepCheck_Analyzer(face.Face()).IsValid())
        throw std::runtime_error(
            "profile must be a valid non-self-intersecting region with interior holes");
    return face.Face();
}

TopoDS_Shape profilePrism(JNIEnv* env, jintArray typeArray, jintArray loopArray,
                          jintArray sizeArray, jdoubleArray parameterArray, double z,
                          double distance) {
    requirePositive(std::abs(distance));
    requireFinite(z + distance);
    BRepPrimAPI_MakePrism prism(
        profileFace(curveWires(env, typeArray, loopArray, sizeArray, parameterArray, z), z),
        gp_Vec(0, 0, distance));
    prism.Build();
    if (!prism.IsDone()) throw std::runtime_error("profile extrusion failed");
    return prism.Shape();
}

TopoDS_Shape revolve(JNIEnv* env, const TopoDS_Face& face, jdoubleArray coordinates, double start,
                     double sweep) {
    const double full = 2 * std::acos(-1.0);
    if (!std::isfinite(start) || !std::isfinite(sweep) || sweep == 0 || std::abs(sweep) > full)
        throw LocalizedDiagnostic{"geometry.revolve.angle"};
    if (!coordinates || env->GetArrayLength(coordinates) != 6)
        throw LocalizedDiagnostic{"geometry.revolve.axis"};
    double values[6];
    env->GetDoubleArrayRegion(coordinates, 0, 6, values);
    if (env->ExceptionCheck()) throw std::runtime_error("could not read revolution axis");
    for (double value : values) requireFinite(value);
    gp_Ax1 axis(gp_Pnt(values[0], values[1], values[2]), gp_Dir(values[3], values[4], values[5]));
    const BRepAdaptor_Surface surface(face);
    if (surface.GetType() != GeomAbs_Plane)
        throw LocalizedDiagnostic{"geometry.revolve.planarFace"};
    const auto plane = surface.Plane();
    const auto normal = plane.Axis().Direction();
    if (normal.IsParallel(axis.Direction(), Precision::Angular()))
        throw LocalizedDiagnostic{"geometry.revolve.zeroVolume"};
    if (plane.Distance(axis.Location()) <= Precision::Confusion() &&
        std::abs(normal.Dot(axis.Direction())) <= Precision::Angular()) {
        gp_Trsf toAxis;
        toAxis.SetTransformation(gp_Ax3(axis.Location(), normal, axis.Direction()));
        auto bounds = exactBounds(BRepBuilderAPI_Transform(face, toAxis, false).Shape());
        if (bounds.CornerMin().Y() < -Precision::Confusion() &&
            bounds.CornerMax().Y() > Precision::Confusion())
            throw LocalizedDiagnostic{"geometry.revolve.crossesProfile"};
    }
    gp_Trsf offset;
    offset.SetRotation(axis, start);
    auto positioned = BRepBuilderAPI_Transform(face, offset, false).Shape();
    if (sweep < 0) axis.Reverse();
    BRepPrimAPI_MakeRevol revolution(positioned, axis, std::abs(sweep), true);
    if (!revolution.IsDone()) throw LocalizedDiagnostic{"geometry.revolve.failed"};
    auto result = revolution.Shape();
    GProp_GProps properties;
    BRepGProp::VolumeProperties(result, properties);
    if (!(properties.Mass() > 0)) throw LocalizedDiagnostic{"geometry.revolve.zeroVolume"};
    return result;
}

template <typename Boolean>
TopoDS_Shape ribBoolean(const TopoDS_Shape& first, const TopTools_ListOfShape& tools,
                        const char* message) {
    TopTools_ListOfShape arguments;
    arguments.Append(first);
    Boolean operation;
    operation.SetArguments(arguments);
    operation.SetTools(tools);
    operation.SetNonDestructive(true);
    operation.Build();
    if (!operation.IsDone() || operation.HasErrors()) throw std::runtime_error(message);
    if constexpr (std::is_same_v<Boolean, BRepAlgoAPI_Fuse>) operation.SimplifyResult();
    return operation.Shape();
}

template <typename Boolean>
TopoDS_Shape ribBoolean(const TopoDS_Shape& first, const TopoDS_Shape& second,
                        const char* message) {
    TopTools_ListOfShape tools;
    tools.Append(second);
    return ribBoolean<Boolean>(first, tools, message);
}

bool ribTouches(const TopoDS_Shape& surface, const TopoDS_Shape& solid) {
    auto common = ribBoolean<BRepAlgoAPI_Common>(surface, solid, "could not classify rib limit");
    return TopExp_Explorer(common, TopAbs_FACE).More();
}

TopoDS_Shape ribPrism(const TopoDS_Wire& profile, const gp_Pnt& start, const gp_Pnt& end,
                      const gp_Vec& sweep, const gp_Vec& thickness, bool fixedDepth) {
    BRepBuilderAPI_MakeWire loop(profile);
    auto farStart = start.Translated(sweep), farEnd = end.Translated(sweep);
    loop.Add(BRepBuilderAPI_MakeEdge(end, farEnd).Edge());
    if (fixedDepth) {
        gp_Trsf translation;
        translation.SetTranslation(sweep);
        auto farProfile = TopoDS::Wire(BRepBuilderAPI_Transform(profile, translation).Shape());
        farProfile.Reverse();
        loop.Add(farProfile);
    } else {
        loop.Add(BRepBuilderAPI_MakeEdge(farEnd, farStart).Edge());
    }
    loop.Add(BRepBuilderAPI_MakeEdge(farStart, start).Edge());
    if (!loop.IsDone()) throw std::runtime_error("could not close rib section");
    BRepBuilderAPI_MakeFace face(gp_Pln(start, gp_Dir(0, 0, 1)), loop.Wire(), true);
    if (!face.IsDone() || !BRepCheck_Analyzer(face.Face()).IsValid())
        throw std::runtime_error("rib profile crosses itself in the sweep direction");
    return BRepPrimAPI_MakePrism(face.Face(), thickness).Shape();
}

double projectedBound(const Bnd_Box& bounds, const gp_Vec& direction, bool maximum) {
    double x0, y0, z0, x1, y1, z1;
    bounds.Get(x0, y0, z0, x1, y1, z1);
    return direction.X() * ((direction.X() >= 0) == maximum ? x1 : x0) +
           direction.Y() * ((direction.Y() >= 0) == maximum ? y1 : y0);
}

TopoDS_Shape nextRib(const TopoDS_Shape& target, const TopoDS_Wire& profile, const gp_Pnt& start,
                     const gp_Pnt& end, const gp_Vec& direction, const gp_Vec& thickness) {
    // Clip the target to the swept section so only hits in front of the profile cast shadows.
    const auto targetBounds = exactBounds(target);
    const double profileMin = projectedBound(exactBounds(profile), direction, false);
    const double depth = projectedBound(targetBounds, direction, true) - profileMin + 1;
    if (depth <= 1) throw std::runtime_error("no next face in the rib direction");
    const auto sweep = direction.Multiplied(depth);
    auto limit = BRepPrimAPI_MakePrism(
        BRepBuilderAPI_MakeEdge(start.Translated(sweep), end.Translated(sweep)).Edge(), thickness);
    auto seed = BRepPrimAPI_MakePrism(profile, thickness);
    auto tool = ribPrism(profile, start, end, sweep, thickness, false);
    auto hits = ribBoolean<BRepAlgoAPI_Common>(tool, target, "could not find rib limit faces");
    // Occlude everything downstream of every hit, including voids that connect around a shelf.
    const double cap = gp_Vec(gp_Pnt(), start.Translated(sweep)).Dot(direction);
    const auto shadowSweep = direction.Multiplied(cap - profileMin + 1);
    TopTools_ListOfShape shadows;
    shadows.Append(target);
    for (TopExp_Explorer solid(hits, TopAbs_SOLID); solid.More(); solid.Next()) {
        for (TopExp_Explorer face(solid.Current(), TopAbs_FACE); face.More(); face.Next()) {
            const auto boundary = TopoDS::Face(face.Current());
            BRepAdaptor_Surface surface(boundary);
            if (surface.GetType() != GeomAbs_Plane)
                throw std::runtime_error(
                    "to next requires planar limit surfaces; choose a fixed rib depth");
            if (std::abs(surface.Plane().Axis().Direction().Dot(gp_Dir(direction))) <=
                Precision::Angular())
                continue;
            BRepPrimAPI_MakePrism shadow(boundary, shadowSweep);
            if (!shadow.IsDone() || !BRepCheck_Analyzer(shadow.Shape()).IsValid())
                throw std::runtime_error(
                    "could not sweep a rib limit face; choose a fixed rib depth");
            shadows.Append(shadow.Shape());
        }
    }
    auto cut = ribBoolean<BRepAlgoAPI_Cut>(tool, shadows, "could not trim rib to its first faces");
    auto result = target;
    bool added = false;
    for (TopExp_Explorer it(cut, TopAbs_SOLID); it.More(); it.Next()) {
        if (!ribTouches(seed.Shape(), it.Current())) continue;
        if (ribTouches(limit.Shape(), it.Current()))
            throw std::runtime_error(
                "no next face across the full rib profile; try reversing or setting a depth");
        result =
            ribBoolean<BRepAlgoAPI_Fuse>(result, it.Current(), "could not join rib to target body");
        added = true;
    }
    if (!added) throw std::runtime_error("no rib material between the profile and target body");
    return result;
}

jlong makeRib(JNIEnv* env, jlong targetId, jintArray types, jintArray loops, jintArray sizes,
              jdoubleArray parameters, jdoubleArray dimensions) {
    jdouble d[8];
    if (!dimensions || env->GetArrayLength(dimensions) != 8)
        throw std::invalid_argument("invalid rib dimensions");
    env->GetDoubleArrayRegion(dimensions, 0, 8, d);
    if (env->ExceptionCheck()) throw std::runtime_error("could not read rib dimensions");
    for (double value : d) requireFinite(value);
    requirePositive(d[5]);
    requireFinite(d[4] + d[5]);
    if (d[6] != 0) requirePositive(d[6]);
    auto wires = curveWires(env, types, loops, sizes, parameters, d[4]);
    if (wires.size() != 1 || BRep_Tool::IsClosed(wires.front()))
        throw std::invalid_argument("rib needs a single open profile");
    auto start = gp_Pnt(d[0], d[1], d[4]), end = gp_Pnt(d[2], d[3], d[4]);
    requirePositive(start.Distance(end));
    gp_Vec direction(gp_Dir(end.Y() - start.Y(), start.X() - end.X(), 0));
    direction.Multiply(d[7]);
    const gp_Vec thickness(0, 0, d[5]);
    auto target = lookup(targetId);
    auto result =
        d[6] == 0
            ? nextRib(*target, wires.front(), start, end, direction, thickness)
            : ribBoolean<BRepAlgoAPI_Fuse>(
                  *target,
                  ribPrism(wires.front(), start, end, direction.Multiplied(d[6]), thickness, true),
                  "could not join rib to target body");
    GProp_GProps before, after;
    BRepGProp::VolumeProperties(*target, before);
    BRepGProp::VolumeProperties(result, after);
    if (after.Mass() <= before.Mass())
        throw std::runtime_error("rib adds no material to target body");
    return own(result);
}

struct EmbossPlacement {
    gp_Pnt origin;
    gp_Vec x;
    gp_Vec y;
    gp_Vec normal;
    double horizontal;
    double vertical;
    double angle;
    bool flip;
};

struct EmbossMapping {
    Handle(Geom_Surface) surface;
    double u;
    double v;
    double uScale;
    double xx;
    double xy;
    double yx;
    double yy;
};

EmbossMapping embossMapping(const TopoDS_Face& face, const EmbossPlacement& placement) {
    const BRepAdaptor_Surface support(face);
    EmbossMapping map{};
    gp_Pnt center;
    gp_Vec du, dv;
    map.uScale = 1;
    if (support.GetType() == GeomAbs_Plane) {
        const auto plane = support.Plane();
        ElSLib::Parameters(plane, placement.origin, map.u, map.v);
        map.surface = new Geom_Plane(plane);
    } else if (support.GetType() == GeomAbs_Cylinder) {
        auto cylinder = support.Cylinder();
        const auto axis = cylinder.Axis();
        const gp_Vec axial(axis.Direction());
        const gp_Vec fromAxis(axis.Location(), placement.origin);
        gp_Vec radial = placement.normal - axial * placement.normal.Dot(axial);
        if (radial.SquareMagnitude() <= Precision::SquareConfusion())
            radial = fromAxis - axial * fromAxis.Dot(axial);
        if (radial.SquareMagnitude() <= Precision::SquareConfusion()) {
            double u = (support.FirstUParameter() + support.LastUParameter()) / 2;
            radial = gp_Vec(axis.Location(), support.Value(u, 0));
        }
        if (placement.flip) radial.Reverse();
        // Center the angular parameter at the sketch to keep a wrapped profile off the seam.
        cylinder.SetPosition(gp_Ax3(axis.Location(), axis.Direction(), gp_Dir(radial)));
        map.v = fromAxis.Dot(axial);
        map.uScale = 1 / cylinder.Radius();
        map.surface = new Geom_CylindricalSurface(cylinder);
    } else {
        throw std::invalid_argument("Emboss supports planar and cylindrical faces");
    }
    map.surface->D1(map.u, map.v, center, du, dv);
    du.Normalize();
    dv.Normalize();
    gp_Vec normal = du.Crossed(dv);
    gp_Vec x = placement.x - normal * placement.x.Dot(normal);
    if (x.SquareMagnitude() <= Precision::SquareConfusion()) x = placement.y.Crossed(normal);
    x.Normalize();
    gp_Vec y = normal.Crossed(x);
    if (y.Dot(placement.y) < 0) y.Reverse();
    if (placement.flip && support.GetType() == GeomAbs_Plane) x.Reverse();
    const double c = std::cos(placement.angle), s = std::sin(placement.angle);
    const gp_Vec rotatedX = x * c + y * s, rotatedY = y * c - x * s;
    map.u += map.uScale * (placement.horizontal * x.Dot(du) + placement.vertical * y.Dot(du));
    map.v += placement.horizontal * x.Dot(dv) + placement.vertical * y.Dot(dv);
    map.xx = rotatedX.Dot(du) * map.uScale;
    map.xy = rotatedY.Dot(du) * map.uScale;
    map.yx = rotatedX.Dot(dv);
    map.yy = rotatedY.Dot(dv);
    return map;
}

TopoDS_Wire embossWire(const TopoDS_Wire& wire, const EmbossMapping& map) {
    BRepBuilderAPI_MakeWire result;
    for (BRepTools_WireExplorer edge(wire); edge.More(); edge.Next()) {
        double first, last;
        auto curve = BRep_Tool::Curve(edge.Current(), first, last);
        auto planar = GeomAPI::To2d(curve, gp_Pln(gp::XOY()));
        Handle(Geom2d_TrimmedCurve) segment = new Geom2d_TrimmedCurve(planar, first, last);
        auto spline = Geom2dConvert::CurveToBSplineCurve(segment);
        for (int i = 1; i <= spline->NbPoles(); ++i) {
            auto p = spline->Pole(i);
            spline->SetPole(i, gp_Pnt2d(map.u + map.xx * p.X() + map.xy * p.Y(),
                                        map.v + map.yx * p.X() + map.yy * p.Y()));
        }
        BRepBuilderAPI_MakeEdge builder(spline, map.surface);
        if (!builder.IsDone()) throw std::runtime_error("Could not wrap a profile edge");
        auto wrapped = builder.Edge();
        wrapped.Orientation(edge.Current().Orientation());
        result.Add(wrapped);
        if (!result.IsDone()) throw std::runtime_error("Wrapped profile is disconnected");
    }
    auto wrapped = result.Wire();
    if (map.xx * map.yy - map.xy * map.yx < 0) wrapped.Reverse();
    return wrapped;
}

TopoDS_Face embossPatch(const TopoDS_Face& profile, const EmbossMapping& map) {
    if (!map.surface->IsUPeriodic()) {
        gp_Pnt origin;
        gp_Vec u, v;
        map.surface->D1(map.u, map.v, origin, u, v);
        const auto x = u * map.xx + v * map.yx, y = u * map.xy + v * map.yy;
        const auto z = x.Crossed(y);
        gp_Trsf transform;
        transform.SetValues(x.X(), y.X(), z.X(), origin.X(), x.Y(), y.Y(), z.Y(), origin.Y(), x.Z(),
                            y.Z(), z.Z(), origin.Z());
        return TopoDS::Face(BRepBuilderAPI_Transform(profile, transform, true).Shape());
    }
    const auto outer = BRepTools::OuterWire(profile);
    BRepBuilderAPI_MakeFace builder(map.surface, embossWire(outer, map), true);
    for (TopExp_Explorer it(profile, TopAbs_WIRE); it.More(); it.Next()) {
        if (!it.Current().IsSame(outer)) builder.Add(embossWire(TopoDS::Wire(it.Current()), map));
    }
    if (!builder.IsDone()) throw std::runtime_error("Could not build wrapped profile");
    auto patch = builder.Face();
    if (!BRepLib::BuildCurves3d(patch) || !BRepCheck_Analyzer(patch).IsValid())
        throw std::runtime_error("Invalid wrapped profile");
    double uMin, uMax, vMin, vMax;
    BRepTools::UVBounds(patch, uMin, uMax, vMin, vMax);
    if (uMax - uMin >= map.surface->UPeriod() - Precision::PConfusion())
        throw std::invalid_argument(
            "Wrapped profile must be narrower than the cylinder circumference");
    return patch;
}

bool sameEmbossSurface(const TopoDS_Face& first, const TopoDS_Face& second) {
    const BRepAdaptor_Surface a(first), b(second);
    if (a.GetType() != b.GetType()) return false;
    if (a.GetType() == GeomAbs_Plane) {
        const auto p = a.Plane(), q = b.Plane();
        return p.Axis().Direction().IsParallel(q.Axis().Direction(), Precision::Angular()) &&
               p.Distance(q.Location()) <= Precision::Confusion();
    }
    if (a.GetType() == GeomAbs_Cylinder) {
        const auto p = a.Cylinder(), q = b.Cylinder();
        return std::abs(p.Radius() - q.Radius()) <= Precision::Confusion() &&
               p.Axis().Direction().IsParallel(q.Axis().Direction(), Precision::Angular()) &&
               gp_Lin(p.Axis()).Distance(q.Location()) <= Precision::Confusion();
    }
    return false;
}

std::vector<TopoDS_Face> embossFaces(JNIEnv* env, const TopoDS_Shape& source, jintArray indices,
                                     bool tangentChain) {
    std::vector<jint> selected(env->GetArrayLength(indices));
    env->GetIntArrayRegion(indices, 0, static_cast<jsize>(selected.size()), selected.data());
    if (env->ExceptionCheck() || selected.empty())
        throw std::invalid_argument("Select emboss faces");
    std::vector<TopoDS_Face> all, faces;
    for (TopExp_Explorer it(source, TopAbs_FACE); it.More(); it.Next())
        all.push_back(TopoDS::Face(it.Current()));
    for (auto index : selected) {
        if (index < 0 || static_cast<size_t>(index) >= all.size())
            throw std::invalid_argument("Missing emboss face reference");
        faces.push_back(all[index]);
    }
    if (!tangentChain) return faces;
    // Continue on adjacent patches of the same developable surface.
    for (size_t i = 0; i < faces.size(); ++i) {
        TopTools_IndexedMapOfShape edges;
        TopExp::MapShapes(faces[i], TopAbs_EDGE, edges);
        for (const auto& candidate : all) {
            if (std::any_of(faces.begin(), faces.end(),
                            [&](const auto& face) { return face.IsSame(candidate); }) ||
                !sameEmbossSurface(faces[i], candidate))
                continue;
            for (TopExp_Explorer edge(candidate, TopAbs_EDGE); edge.More(); edge.Next()) {
                if (!edges.Contains(edge.Current())) continue;
                faces.push_back(candidate);
                break;
            }
        }
    }
    return faces;
}

template <typename Boolean>
TopoDS_Shape embossBoolean(const TopoDS_Shape& source, const TopTools_ListOfShape& tools) {
    Boolean operation;
    TopTools_ListOfShape arguments;
    arguments.Append(source);
    operation.SetArguments(arguments);
    operation.SetTools(tools);
    operation.SetNonDestructive(true);
    operation.Build();
    if (!operation.IsDone() || operation.HasErrors())
        throw std::runtime_error("Emboss Boolean operation failed");
    operation.SimplifyResult();
    return operation.Shape();
}

void appendEmbossTools(const TopoDS_Face& profile, const TopoDS_Face& face,
                       const EmbossPlacement& placement, double depth,
                       TopTools_ListOfShape& tools) {
    auto patch = embossPatch(profile, embossMapping(face, placement));
    TopTools_ListOfShape support;
    support.Append(face);
    auto clipped = embossBoolean<BRepAlgoAPI_Common>(patch, support);
    const BRepAdaptor_Surface surface(face);
    for (TopExp_Explorer it(clipped, TopAbs_FACE); it.More(); it.Next()) {
        auto part = TopoDS::Face(it.Current());
        if (surface.GetType() == GeomAbs_Plane) {
            const auto plane = surface.Plane();
            const auto frame = plane.Position();
            auto normal = gp_Vec(frame.XDirection()).Crossed(gp_Vec(frame.YDirection()));
            if (face.Orientation() == TopAbs_REVERSED) normal.Reverse();
            BRepPrimAPI_MakePrism prism(part, normal * depth);
            prism.Build();
            if (!prism.IsDone()) throw std::runtime_error("Could not extrude the emboss patch");
            tools.Append(prism.Shape());
            continue;
        }
        const auto cylinder = surface.Cylinder();
        const bool reversedCylinder = !cylinder.Direct();
        part.Orientation((face.Orientation() == TopAbs_REVERSED) != reversedCylinder
                             ? TopAbs_REVERSED
                             : TopAbs_FORWARD);
        requirePositive(cylinder.Radius() +
                        (part.Orientation() == TopAbs_REVERSED ? -depth : depth));
        BRepOffsetAPI_MakeThickSolid thick;
        thick.MakeThickSolidBySimple(part, depth);
        if (!thick.IsDone() || thick.Shape().ShapeType() != TopAbs_SOLID)
            throw std::runtime_error("Could not offset emboss to the requested depth");
        auto solid = TopoDS::Solid(thick.Shape());
        if (!BRepLib::OrientClosedSolid(solid) || !BRepCheck_Analyzer(solid).IsValid())
            throw std::runtime_error("Could not close the embossed volume");
        tools.Append(solid);
    }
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

TopoDS_Shape subshape(const TopoDS_Shape& shape, TopAbs_ShapeEnum type, int index) {
    for (TopExp_Explorer it(shape, type); it.More(); it.Next(), --index)
        if (index == 0) return it.Current();
    throw std::invalid_argument("Selected sweep geometry no longer exists");
}

struct End {
    gp_Pnt point;
    gp_Vec direction;
};

End curveEnd(const TopoDS_Edge& edge, bool end) {
    BRepAdaptor_Curve curve(edge);
    const bool reversed = edge.Orientation() == TopAbs_REVERSED;
    End result;
    curve.D1(end != reversed ? curve.LastParameter() : curve.FirstParameter(), result.point,
             result.direction);
    if (reversed) result.direction.Reverse();
    return result;
}

std::vector<TopoDS_Edge> orderedEdges(const TopoDS_Wire& wire) {
    std::vector<TopoDS_Edge> edges;
    for (BRepTools_WireExplorer it(wire); it.More(); it.Next()) edges.push_back(it.Current());
    if (edges.empty()) throw std::invalid_argument("Sweep path has no edges");
    return edges;
}

TopoDS_Wire buildWire(const std::vector<TopoDS_Edge>& edges) {
    BRepBuilderAPI_MakeWire wire;
    for (const auto& edge : edges) {
        wire.Add(edge);
        if (!wire.IsDone()) throw std::runtime_error("Sweep path is disconnected");
    }
    return wire.Wire();
}

void extendChain(std::vector<TopoDS_Edge>& edges, std::vector<TopoDS_Edge>& candidates, bool end) {
    while (!candidates.empty()) {
        const auto tip = curveEnd(end ? edges.back() : edges.front(), end);
        const auto other = curveEnd(end ? edges.front() : edges.back(), !end);
        if (tip.point.Distance(other.point) <= Precision::Confusion()) return;
        auto match = candidates.end();
        TopoDS_Edge next;
        for (auto it = candidates.begin(); it != candidates.end(); ++it) {
            for (bool reverse : {false, true}) {
                auto edge = *it;
                if (reverse) edge.Reverse();
                const auto endpoint = curveEnd(edge, !end);
                if (endpoint.point.Distance(tip.point) > Precision::Confusion() ||
                    endpoint.direction.SquareMagnitude() <= Precision::SquareConfusion() ||
                    tip.direction.SquareMagnitude() <= Precision::SquareConfusion() ||
                    endpoint.direction.Angle(tip.direction) > 1e-4)
                    continue;
                if (match != candidates.end()) return;
                match = it;
                next = edge;
            }
        }
        if (match == candidates.end()) return;
        if (end)
            edges.push_back(next);
        else
            edges.insert(edges.begin(), next);
        candidates.erase(match);
    }
}

TopoDS_Wire sweepPath(std::vector<TopoDS_Edge> edges, std::vector<TopoDS_Edge> candidates,
                      bool reverse, double fraction) {
    extendChain(edges, candidates, true);
    extendChain(edges, candidates, false);
    if (reverse) {
        std::reverse(edges.begin(), edges.end());
        for (auto& edge : edges) edge.Reverse();
    }
    if (fraction == 1) return buildWire(edges);
    std::vector<double> lengths;
    double length = 0;
    for (const auto& edge : edges) {
        const double segment = GCPnts_AbscissaPoint::Length(BRepAdaptor_Curve(edge));
        lengths.push_back(segment);
        length += segment;
    }
    double remaining = fraction * length;
    requirePositive(remaining);
    std::vector<TopoDS_Edge> trimmed;
    for (size_t i = 0; i < edges.size() && remaining > Precision::Confusion(); ++i) {
        const auto& edge = edges[i];
        if (remaining >= lengths[i] - Precision::Confusion()) {
            trimmed.push_back(edge);
            remaining -= lengths[i];
            continue;
        }
        BRepAdaptor_Curve curve(edge);
        const bool reversed = edge.Orientation() == TopAbs_REVERSED;
        double start = reversed ? curve.LastParameter() : curve.FirstParameter();
        GCPnts_AbscissaPoint stop(curve, reversed ? -remaining : remaining, start);
        if (!stop.IsDone()) throw std::runtime_error("Could not locate sweep end along path");
        double first, last;
        const auto geometry = BRep_Tool::Curve(edge, first, last);
        BRepBuilderAPI_MakeEdge partial(geometry, std::min(start, stop.Parameter()),
                                        std::max(start, stop.Parameter()));
        auto result = partial.Edge();
        if (reversed) result.Reverse();
        trimmed.push_back(result);
        break;
    }
    return buildWire(trimmed);
}

struct PathStations {
    std::vector<TopoDS_Edge> edges;
    std::vector<double> lengths;
    double length = 0;

    explicit PathStations(const TopoDS_Wire& wire) : edges(orderedEdges(wire)) {
        for (const auto& edge : edges) {
            double span = GCPnts_AbscissaPoint::Length(BRepAdaptor_Curve(edge));
            lengths.push_back(span);
            length += span;
        }
        requirePositive(length);
    }

    End at(double fraction) const {
        double remaining = fraction * length;
        for (size_t i = 0; i < edges.size(); ++i) {
            if (remaining <= Precision::Confusion()) return curveEnd(edges[i], false);
            if (remaining > lengths[i] + Precision::Confusion()) {
                remaining -= lengths[i];
                continue;
            }
            if (remaining >= lengths[i] - Precision::Confusion()) return curveEnd(edges[i], true);
            BRepAdaptor_Curve curve(edges[i]);
            const bool reversed = edges[i].Orientation() == TopAbs_REVERSED;
            GCPnts_AbscissaPoint point(curve, reversed ? -remaining : remaining,
                                       reversed ? curve.LastParameter() : curve.FirstParameter());
            if (!point.IsDone()) throw std::runtime_error("Could not evaluate sweep station");
            End station;
            curve.D1(point.Parameter(), station.point, station.direction);
            if (reversed) station.direction.Reverse();
            return station;
        }
        return curveEnd(edges.back(), true);
    }

    double perpendicularFraction(const gp_Pnt& point) const {
        double best = std::numeric_limits<double>::infinity(), fraction = 0, offset = 0;
        for (size_t i = 0; i < edges.size(); ++i) {
            const auto& edge = edges[i];
            double first, last;
            const auto geometry = BRep_Tool::Curve(edge, first, last);
            GeomAPI_ProjectPointOnCurve projection(point, geometry, first, last);
            for (int p = 1; p <= projection.NbPoints(); ++p) {
                auto parameter = projection.Parameter(p);
                if (parameter < first || parameter > last || projection.Distance(p) >= best)
                    continue;
                const bool reversed = edge.Orientation() == TopAbs_REVERSED;
                BRepAdaptor_Curve curve(edge);
                double fromStart = reversed ? GCPnts_AbscissaPoint::Length(curve, parameter, last)
                                            : GCPnts_AbscissaPoint::Length(curve, first, parameter);
                double candidate = (offset + fromStart) / length;
                if (candidate > Precision::Confusion()) {
                    best = projection.Distance(p);
                    fraction = std::min(candidate, 1.0);
                }
            }
            offset += lengths[i];
        }
        if (fraction == 0)
            throw std::invalid_argument("Guide end has no perpendicular point on the sweep path");
        return fraction;
    }

    gp_Pnt atPlane(const End& station, double reference) const {
        Handle(Geom_Plane) plane = new Geom_Plane(station.point, gp_Dir(station.direction));
        auto expected = at(reference).point;
        double best = std::numeric_limits<double>::infinity();
        gp_Pnt point;
        for (const auto& edge : edges) {
            double first, last;
            const auto geometry = BRep_Tool::Curve(edge, first, last);
            Handle(Geom_TrimmedCurve) trimmed = new Geom_TrimmedCurve(geometry, first, last);
            GeomAPI_IntCS crossing(trimmed, plane);
            if (!crossing.IsDone()) continue;
            for (int i = 1; i <= crossing.NbPoints(); ++i) {
                const auto hit = crossing.Point(i);
                double gap = hit.SquareDistance(expected);
                if (gap < best) {
                    point = hit;
                    best = gap;
                }
            }
        }
        if (!std::isfinite(best))
            throw std::invalid_argument("Section plane does not meet the sweep guide rail");
        return point;
    }
};

TopoDS_Shape joinSweep(const TopoDS_Shape& left, const TopoDS_Shape& right, bool cut) {
    TopTools_ListOfShape arguments, tools;
    arguments.Append(left);
    tools.Append(right);
    BRepAlgoAPI_Cut difference;
    BRepAlgoAPI_Fuse unionOp;
    auto& operation = cut ? static_cast<BRepAlgoAPI_BooleanOperation&>(difference)
                          : static_cast<BRepAlgoAPI_BooleanOperation&>(unionOp);
    operation.SetArguments(arguments);
    operation.SetTools(tools);
    operation.SetNonDestructive(true);
    operation.Build();
    if (!operation.IsDone() || operation.HasErrors())
        throw std::runtime_error("Sweep boolean failed");
    operation.SimplifyResult();
    return operation.Shape();
}

TopoDS_Shape sweepBody(const TopoDS_Shape& body, const gp_Vec& delta) {
    TopoDS_Shape result = body;
    for (TopExp_Explorer it(body, TopAbs_FACE); it.More(); it.Next()) {
        const auto face = TopoDS::Face(it.Current());
        BRepAdaptor_Surface surface(face);
        if (surface.GetType() != GeomAbs_Plane)
            throw std::invalid_argument("Solid sweep requires a body with planar faces");
        gp_Vec normal(surface.Plane().Axis().Direction());
        if (face.Orientation() == TopAbs_REVERSED) normal.Reverse();
        if (normal.Dot(delta) > Precision::Confusion())
            result = joinSweep(result, BRepPrimAPI_MakePrism(face, delta).Shape(), false);
    }
    return result;
}

bool planarBody(const TopoDS_Shape& body) {
    for (TopExp_Explorer it(body, TopAbs_FACE); it.More(); it.Next())
        if (BRepAdaptor_Surface(TopoDS::Face(it.Current())).GetType() != GeomAbs_Plane)
            return false;
    return true;
}

gp_Vec axisProjection(const gp_Vec& direction, const gp_Vec& axis) {
    return direction - axis * direction.Dot(axis);
}

TopoDS_Shape sweepMovingBody(const TopoDS_Shape& body, const PathStations& path, bool parallel,
                             const gp_Vec& alignment, double taper, double twist) {
    const auto start = path.at(0);
    auto axis = alignment;
    bool aligned = axis.SquareMagnitude() > Precision::SquareConfusion();
    if (aligned) axis.Normalize();
    double x1, y1, z1, x2, y2, z2;
    exactBounds(body).Get(x1, y1, z1, x2, y2, z2);
    double width = std::min({x2 - x1, y2 - y1, z2 - z1});
    requirePositive(width);
    auto radius = std::max(start.point.Distance(gp_Pnt(x1, y1, z1)),
                           start.point.Distance(gp_Pnt(x2, y2, z2)));
    radius = std::max(radius, gp_Pnt(x1, y1, z1).Distance(gp_Pnt(x2, y2, z2)));
    double endScale = 1 - path.length * std::tan(taper * std::acos(-1.0) / 180) / radius;
    if (endScale <= Precision::Confusion())
        throw std::invalid_argument("Sweep taper collapses the solid");
    // Fuse overlapping poses. Bound distance and angular change independently so small bodies
    // and tight bends get more poses; fail explicitly if the requested travel cannot be resolved.
    double travel = path.length / (0.25 * width * std::min(1.0, endScale));
    double turn = std::abs(twist) / 4;
    const auto initial = gp_Dir(start.direction);
    auto previous = initial;
    for (int i = 1; i <= 32 && !parallel; ++i) {
        auto current = gp_Dir(path.at(static_cast<double>(i) / 32).direction);
        turn += previous.Angle(current) * 180 / std::acos(-1.0) / 4;
        previous = current;
    }
    double requested = std::max({1.0, std::ceil(travel), std::ceil(turn)});
    if (requested > 160)
        throw std::invalid_argument(
            "Solid sweep requires too many poses; shorten the path or reduce the angles");
    const int steps = static_cast<int>(requested);
    previous = initial;
    auto projected = aligned ? axisProjection(start.direction.Normalized(), axis) : gp_Vec();
    double alignedAngle = 0;
    gp_Quaternion transport;
    TopTools_ListOfShape arguments, poses;
    arguments.Append(body);
    for (int i = 1; i <= steps; ++i) {
        const double t = static_cast<double>(i) / steps;
        const auto station = path.at(t);
        const gp_Dir tangent(station.direction);
        if (aligned) {
            auto next = axisProjection(gp_Vec(tangent), axis);
            if (next.SquareMagnitude() > 1e-12) {
                if (projected.SquareMagnitude() > 1e-12)
                    alignedAngle +=
                        std::atan2(axis.Dot(projected.Crossed(next)), projected.Dot(next));
                projected = next;
            }
            transport.SetVectorAndAngle(axis, alignedAngle);
        } else if (!parallel) {
            gp_Quaternion turnToTangent{gp_Vec(previous), gp_Vec(tangent)};
            transport = turnToTangent * transport;
            previous = tangent;
        }
        gp_Trsf orientation, spin, resize, move;
        orientation.SetRotation(transport);
        orientation.SetTranslationPart(
            gp_Vec(start.point.XYZ() - transport.Multiply(gp_Vec(start.point.XYZ())).XYZ()));
        auto twistAxis = aligned ? gp_Dir(axis) : parallel ? initial : tangent;
        spin.SetRotation(gp_Ax1(start.point, twistAxis), t * twist * std::acos(-1.0) / 180);
        resize.SetScale(start.point, 1 + t * (endScale - 1));
        move.SetTranslation(gp_Vec(start.point, station.point));
        poses.Append(
            BRepBuilderAPI_Transform(body, move * spin * orientation * resize, true).Shape());
    }
    BRepAlgoAPI_Fuse fuse;
    fuse.SetArguments(arguments);
    fuse.SetTools(poses);
    fuse.SetNonDestructive(true);
    fuse.Build();
    if (!fuse.IsDone() || fuse.HasErrors())
        throw std::runtime_error("Could not unite the solid sweep poses");
    fuse.SimplifyResult();
    return fuse.Shape();
}

TopoDS_Wire pathOnSurface(const TopoDS_Wire& path, const TopoDS_Face& face) {
    auto copy = TopoDS::Wire(BRepBuilderAPI_Copy(path).Shape());
    const auto surface = BRep_Tool::Surface(face);
    for (const auto& edge : orderedEdges(copy)) {
        BRepAdaptor_Curve curve(edge);
        for (int i = 0; i <= 8; ++i) {
            double u =
                curve.FirstParameter() + (curve.LastParameter() - curve.FirstParameter()) * i / 8;
            GeomAPI_ProjectPointOnSurf projection(curve.Value(u), surface);
            if (!projection.IsDone() || projection.NbPoints() == 0 ||
                projection.LowerDistance() > 1e-5)
                throw std::invalid_argument("Sweep path must lie on the guide surface");
        }
        ShapeFix_Edge fix;
        fix.FixAddPCurve(edge, face, false, 1e-5);
        double first, last;
        if (BRep_Tool::CurveOnSurface(edge, face, first, last).IsNull())
            throw std::invalid_argument("Could not place sweep path on the guide surface");
    }
    return copy;
}

TopoDS_Shape sweepLoop(const TopoDS_Wire& boundary, const gp_Pln& plane, const TopoDS_Wire& path,
                       const TopoDS_Shape& guide, bool parallel, bool perpendicularRail) {
    const auto spine = !guide.IsNull() && guide.ShapeType() == TopAbs_FACE
                           ? pathOnSurface(path, TopoDS::Face(guide))
                           : path;
    BRepOffsetAPI_MakePipeShell pipe(spine);
    if (!guide.IsNull() && guide.ShapeType() == TopAbs_WIRE) {
        pipe.SetMode(TopoDS::Wire(guide), !perpendicularRail, BRepFill_NoContact);
    } else if (!guide.IsNull()) {
        if (!pipe.SetMode(guide))
            throw std::invalid_argument("Sweep path must lie on the guide surface");
    } else if (parallel) {
        pipe.SetMode(plane.Position().Ax2());
    }
    pipe.SetTransitionMode(BRepBuilderAPI_RightCorner);
    pipe.Add(boundary, false, !parallel && guide.IsNull());
    pipe.Build();
    if (!pipe.IsDone() || !pipe.MakeSolid())
        throw std::runtime_error("Could not sweep the selected section");
    return pipe.Shape();
}

TopoDS_Shape sweepScaledRail(const TopoDS_Wire& boundary, const gp_Pln& plane,
                             const PathStations& path, const PathStations& rail, bool stretch,
                             bool perpendicularRail) {
    const auto start = path.at(0);
    const auto railStart = rail.at(0).point;
    const gp_Dir normal(plane.Axis().Direction());
    if (plane.Distance(railStart) > Precision::Confusion())
        throw std::invalid_argument("The guide rail must start in the sweep section plane");
    const gp_Vec initialX(start.point, railStart);
    requirePositive(initialX.Magnitude());
    const gp_Ax3 initial(start.point, normal, gp_Dir(initialX));
    BRepOffsetAPI_ThruSections loft(true, false);
    loft.CheckCompatibility(false);
    constexpr int steps = 32;
    for (int i = 0; i <= steps; ++i) {
        const double t = static_cast<double>(i) / steps;
        const auto station = path.at(t);
        gp_Vec z{gp_Dir(station.direction)};
        if (normal.Dot(gp_Dir(start.direction)) < 0) z.Reverse();
        const auto railPoint = perpendicularRail ? rail.atPlane(station, t) : rail.at(t).point;
        const gp_Vec separation(station.point, railPoint);
        const auto x = separation - z * separation.Dot(z);
        requirePositive(x.Magnitude());
        double ratio = x.Magnitude() / initialX.Magnitude();
        gp_Trsf move;
        move.SetDisplacement(initial, gp_Ax3(station.point, gp_Dir(z), gp_Dir(x)));
        TopoDS_Shape section = boundary;
        if (i != 0) {
            if (stretch) {
                gp_GTrsf affinity;
                affinity.SetAffinity(gp_Ax2(start.point, initial.XDirection()), ratio);
                section = BRepBuilderAPI_GTransform(boundary, affinity, true).Shape();
            } else {
                gp_Trsf scale;
                scale.SetScale(start.point, ratio);
                section = BRepBuilderAPI_Transform(boundary, scale, true).Shape();
            }
            section = BRepBuilderAPI_Transform(section, move, true).Shape();
        }
        loft.AddWire(TopoDS::Wire(section));
    }
    loft.Build();
    if (!loft.IsDone())
        throw std::runtime_error("Could not scale the sweep section along the guide rail");
    return loft.Shape();
}

TopoDS_Shape sweepVariableLoop(const TopoDS_Wire& boundary, const gp_Pnt& start,
                               const gp_Vec& delta, const gp_Dir& axis, double scale,
                               double twist) {
    BRepOffsetAPI_ThruSections loft(true, false);
    loft.CheckCompatibility(false);
    const int steps = std::max(1, static_cast<int>(std::ceil(std::abs(twist) / 10)));
    for (int i = 0; i <= steps; ++i) {
        const double t = static_cast<double>(i) / steps;
        gp_Trsf rotation, scaling, translation;
        rotation.SetRotation(gp_Ax1(start, axis), t * twist * std::acos(-1.0) / 180);
        scaling.SetScale(start, 1 + t * (scale - 1));
        translation.SetTranslation(delta * t);
        loft.AddWire(TopoDS::Wire(
            BRepBuilderAPI_Transform(boundary, translation * rotation * scaling, true).Shape()));
    }
    loft.Build();
    if (!loft.IsDone()) throw std::runtime_error("Could not build tapered or twisted sweep");
    return loft.Shape();
}

bool straightSweepPath(const std::vector<TopoDS_Edge>& edges, const End& start) {
    if (BRepAdaptor_Curve(edges.front()).GetType() != GeomAbs_Line) return false;
    const gp_Dir direction(start.direction);
    for (const auto& edge : edges) {
        BRepAdaptor_Curve curve(edge);
        if (curve.GetType() != GeomAbs_Line) return false;
        const auto next = curveEnd(edge, false);
        if (!gp_Dir(next.direction).IsEqual(direction, Precision::Angular()) ||
            gp_Lin(start.point, direction).Distance(next.point) > Precision::Confusion())
            return false;
    }
    return true;
}

TopoDS_Shape sweepSection(const TopoDS_Shape& section, const TopoDS_Wire& path,
                          const TopoDS_Shape& guide, int scale, bool parallel, const gp_Vec& axis,
                          double taper, double twist, bool perpendicularRail) {
    const auto edges = orderedEdges(path);
    const auto start = curveEnd(edges.front(), false);
    const bool straight = straightSweepPath(edges, start);
    const gp_Vec delta(start.point, curveEnd(edges.back(), true).point);
    if (section.ShapeType() != TopAbs_FACE) {
        if (straight && taper == 0 && twist == 0 && planarBody(section))
            return sweepBody(section, delta);
        return sweepMovingBody(section, PathStations(path), parallel, axis, taper, twist);
    }
    const auto face = TopoDS::Face(section);
    BRepAdaptor_Surface surface(face);
    if (surface.GetType() != GeomAbs_Plane)
        throw std::invalid_argument("Sweep section face must be planar");
    const auto plane = surface.Plane();
    if (plane.Distance(start.point) > Precision::Confusion())
        throw std::invalid_argument("The start of the sweep path must lie in the section plane");
    const auto outer = BRepTools::OuterWire(face);
    const bool variable = taper != 0 || twist != 0;
    double endScale = 1;
    if (variable) {
        if (!straight || !gp_Dir(start.direction).IsParallel(plane.Axis().Direction(), 1e-7))
            throw std::invalid_argument(
                "Taper and twist require a straight path normal to the section");
        double radius = 0;
        for (const auto& edge : orderedEdges(outer)) {
            BRepAdaptor_Curve curve(edge);
            for (int i = 0; i <= 32; ++i) {
                const auto u = curve.FirstParameter() +
                               (curve.LastParameter() - curve.FirstParameter()) * i / 32;
                radius = std::max(radius, start.point.Distance(curve.Value(u)));
            }
        }
        endScale -= delta.Magnitude() * std::tan(taper * std::acos(-1.0) / 180) / radius;
        if (endScale <= Precision::Confusion())
            throw std::invalid_argument("Sweep taper collapses the section");
    }
    auto sweep = [&](const TopoDS_Wire& wire) {
        if (variable)
            return sweepVariableLoop(wire, start.point, delta, gp_Dir(start.direction), endScale,
                                     twist);
        if (scale != 0)
            return sweepScaledRail(wire, plane, PathStations(path),
                                   PathStations(TopoDS::Wire(guide)), scale == 2,
                                   perpendicularRail);
        return sweepLoop(wire, plane, path, guide, parallel, perpendicularRail);
    };
    auto solid = sweep(TopoDS::Wire(outer.Oriented(TopAbs_FORWARD)));
    for (TopExp_Explorer it(face, TopAbs_WIRE); it.More(); it.Next()) {
        if (!it.Current().IsSame(outer))
            solid =
                joinSweep(solid, sweep(TopoDS::Wire(it.Current().Oriented(TopAbs_FORWARD))), true);
    }
    return solid;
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
JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_rib(
    JNIEnv* env, jclass, jlong target, jintArray types, jintArray loops, jintArray sizes,
    jdoubleArray parameters, jdoubleArray dimensions) {
    return guarded<jlong>(env, "rib", 0, [&] {
        return makeRib(env, target, types, loops, sizes, parameters, dimensions);
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_sweepSketchShape(
    JNIEnv* env, jclass, jintArray types, jintArray groups, jintArray sizes,
    jdoubleArray parameters, jdouble z, jdoubleArray placement, jboolean section, jboolean reverse,
    jdouble fraction) {
    return guarded<jlong>(env, "sweep sketch geometry", 0, [&] {
        const auto wires = curveWires(env, types, groups, sizes, parameters, z);
        TopoDS_Shape shape;
        if (section) {
            shape = profileFace(wires, z);
        } else {
            auto edges = orderedEdges(wires.front());
            std::vector<TopoDS_Edge> candidates;
            for (size_t i = 1; i < wires.size(); ++i) {
                const auto group = orderedEdges(wires[i]);
                candidates.insert(candidates.end(), group.begin(), group.end());
            }
            shape = sweepPath(std::move(edges), std::move(candidates), reverse, fraction);
        }
        return registerShape(
            BRepBuilderAPI_Transform(shape, rigidTransform(env, placement), true).Shape());
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_sweepBodyShape(
    JNIEnv* env, jclass, jlong token, jint face, jint edge, jboolean chain, jboolean reverse,
    jdouble fraction) {
    return guarded<jlong>(env, "sweep body geometry", 0, [&] {
        const auto source = lookup(token);
        if (face >= 0) return registerShape(subshape(*source, TopAbs_FACE, face));
        if (edge < 1) return registerShape(*source);
        const auto seed = TopoDS::Edge(subshape(*source, TopAbs_EDGE, edge - 1));
        std::vector<TopoDS_Edge> candidates;
        if (chain) {
            for (TopExp_Explorer it(*source, TopAbs_EDGE); it.More(); it.Next()) {
                const auto candidate = TopoDS::Edge(it.Current());
                if (!candidate.IsSame(seed) && !BRep_Tool::Degenerated(candidate) &&
                    std::none_of(candidates.begin(), candidates.end(),
                                 [&](const auto& known) { return known.IsSame(candidate); }))
                    candidates.push_back(candidate);
            }
        }
        return registerShape(sweepPath({seed}, std::move(candidates), reverse, fraction));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_sweep(
    JNIEnv* env, jclass, jlong section, jlong path, jlong guide, jint scale, jboolean parallel,
    jdoubleArray alignment, jdouble taper, jdouble twist, jboolean perpendicularRail) {
    return guarded<jlong>(env, "sweep", 0, [&] {
        const auto guideShape = guide == 0 ? TopoDS_Shape() : *lookup(guide);
        double direction[3]{};
        if (env->GetArrayLength(alignment) == 3)
            env->GetDoubleArrayRegion(alignment, 0, 3, direction);
        return own(sweepSection(*lookup(section), TopoDS::Wire(*lookup(path)), guideShape, scale,
                                parallel, gp_Vec(direction[0], direction[1], direction[2]), taper,
                                twist, perpendicularRail));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_trimSweepPath(
    JNIEnv* env, jclass, jlong token, jlong rail, jdouble fraction) {
    return guarded<jlong>(env, "sweep extent", 0, [&] {
        const auto path = TopoDS::Wire(*lookup(token));
        if (rail != 0) {
            const auto railEnd = curveEnd(orderedEdges(TopoDS::Wire(*lookup(rail))).back(), true);
            fraction *= PathStations(path).perpendicularFraction(railEnd.point);
        }
        return registerShape(fraction == 1 ? path
                                           : sweepPath(orderedEdges(path), {}, false, fraction));
    });
}

JNIEXPORT jdoubleArray JNICALL
Java_dev_voxelbrew_engine_geometry_NativeKernel_sweepPathTrace(JNIEnv* env, jclass, jlong token) {
    return guarded<jdoubleArray>(env, "sweep path trace", nullptr, [&] {
        PathStations path(TopoDS::Wire(*lookup(token)));
        constexpr int count = 65;
        std::vector<jdouble> coordinates;
        coordinates.reserve(count * 3);
        for (int i = 0; i < count; ++i) {
            const auto point = path.at(static_cast<double>(i) / (count - 1)).point;
            coordinates.insert(coordinates.end(), {point.X(), point.Y(), point.Z()});
        }
        auto result = env->NewDoubleArray(static_cast<jsize>(coordinates.size()));
        if (result)
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(coordinates.size()),
                                      coordinates.data());
        return result;
    });
}
JNIEXPORT jobject JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_surfaceAnalysis(
    JNIEnv* env, jclass, jlong token, jboolean withComb) {
    return guarded<jobject>(env, "surface analysis", nullptr, [&]() -> jobject {
        auto shape = BRepBuilderAPI_Copy(*lookup(token), true, false).Shape();
        BRepMesh_IncrementalMesh mesher(shape, 0.04, false, 0.15);
        if (!mesher.IsDone()) throw std::runtime_error("Could not mesh the sweep for analysis");
        std::vector<jdouble> vertices, comb;
        std::vector<jint> triangles;
        for (TopExp_Explorer it(shape, TopAbs_FACE); it.More(); it.Next()) {
            const auto face = TopoDS::Face(it.Current());
            BRepAdaptor_Surface surface(face);
            BRepLProp_SLProps properties(surface, 2, Precision::Confusion());
            TopLoc_Location location;
            auto mesh = BRep_Tool::Triangulation(face, location);
            if (mesh.IsNull() || !mesh->HasUVNodes()) continue;
            if (vertices.size() / 9 + mesh->NbNodes() > 500000)
                throw std::runtime_error("Sweep analysis mesh exceeds the preview limit");
            const double u0 = surface.FirstUParameter(), u1 = surface.LastUParameter();
            const double v0 = surface.FirstVParameter(), v1 = surface.LastVParameter();
            const bool backwards = face.Orientation() == TopAbs_REVERSED;
            const auto base = static_cast<jint>(vertices.size() / 9);
            for (int n = 1; n <= mesh->NbNodes(); ++n) {
                const auto point = mesh->Node(n).Transformed(location.Transformation());
                const auto uv = mesh->UVNode(n);
                properties.SetParameters(uv.X(), uv.Y());
                gp_Vec normal;
                if (properties.IsNormalDefined()) normal = gp_Vec(properties.Normal());
                if (backwards) normal.Reverse();
                double curvature = properties.IsCurvatureDefined()
                                       ? std::max(std::abs(properties.MaxCurvature()),
                                                  std::abs(properties.MinCurvature()))
                                       : 0;
                vertices.insert(
                    vertices.end(),
                    {point.X(), point.Y(), point.Z(), normal.X(), normal.Y(), normal.Z(), curvature,
                     (uv.X() - u0) / (u1 - u0), (uv.Y() - v0) / (v1 - v0)});
            }
            for (int n = 1; n <= mesh->NbTriangles(); ++n) {
                int a, b, c;
                mesh->Triangle(n).Get(a, b, c);
                if (backwards) std::swap(b, c);
                triangles.insert(triangles.end(), {base + a - 1, base + b - 1, base + c - 1});
            }
            if (!withComb) continue;
            for (int direction = 0; direction < 2; ++direction) {
                for (int line = 1; line <= 3; ++line) {
                    for (int step = 1; step < 16; ++step) {
                        double across = line / 4.0, along = step / 16.0;
                        double u = u0 + (u1 - u0) * (direction == 0 ? along : across);
                        double v = v0 + (v1 - v0) * (direction == 0 ? across : along);
                        BRepClass_FaceClassifier classifier(face, gp_Pnt2d(u, v),
                                                            Precision::Confusion());
                        if (classifier.State() != TopAbs_IN) continue;
                        gp_Pnt point;
                        gp_Vec du, dv, duu, dvv, duv;
                        surface.D2(u, v, point, du, dv, duu, dvv, duv);
                        auto normal = du.Crossed(dv);
                        double speed = (direction == 0 ? du : dv).SquareMagnitude();
                        if (normal.SquareMagnitude() <= Precision::SquareConfusion() ||
                            speed <= Precision::SquareConfusion())
                            continue;
                        normal.Normalize();
                        const auto acceleration = direction == 0 ? duu : dvv;
                        double length =
                            std::min(5.0, 5 * std::abs(acceleration.Dot(normal)) / speed);
                        if (length < 0.01) continue;
                        const auto tip = point.Translated(normal * (backwards ? -length : length));
                        comb.insert(comb.end(),
                                    {point.X(), point.Y(), point.Z(), tip.X(), tip.Y(), tip.Z()});
                    }
                }
            }
        }
        const auto points = env->NewDoubleArray(static_cast<jsize>(vertices.size()));
        const auto faces = env->NewIntArray(static_cast<jsize>(triangles.size()));
        const auto teeth = env->NewDoubleArray(static_cast<jsize>(comb.size()));
        if (!points || !faces || !teeth) return nullptr;
        if (!vertices.empty())
            env->SetDoubleArrayRegion(points, 0, static_cast<jsize>(vertices.size()),
                                      vertices.data());
        if (!triangles.empty())
            env->SetIntArrayRegion(faces, 0, static_cast<jsize>(triangles.size()),
                                   triangles.data());
        if (!comb.empty())
            env->SetDoubleArrayRegion(teeth, 0, static_cast<jsize>(comb.size()), comb.data());
        const auto type = env->FindClass("dev/voxelbrew/engine/geometry/SurfaceAnalysis");
        const auto ctor = type ? env->GetMethodID(type, "<init>", "([D[I[D)V") : nullptr;
        return ctor ? env->NewObject(type, ctor, points, faces, teeth) : nullptr;
    });
}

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

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_emboss(
    JNIEnv* env, jclass, jlong id, jintArray selected, jdoubleArray frame, jdoubleArray alignment,
    jboolean flip, jboolean tangentChain, jobjectArray types, jobjectArray loops,
    jobjectArray sizes, jobjectArray parameters) {
    return guarded<jlong>(env, "emboss", 0, [&] {
        const auto count = env->GetArrayLength(types);
        if (count < 1 || env->GetArrayLength(loops) != count ||
            env->GetArrayLength(sizes) != count || env->GetArrayLength(parameters) != count ||
            env->GetArrayLength(frame) != 12 || env->GetArrayLength(alignment) != 4)
            throw std::invalid_argument("Invalid emboss inputs");
        double m[12], a[4];
        env->GetDoubleArrayRegion(frame, 0, 12, m);
        env->GetDoubleArrayRegion(alignment, 0, 4, a);
        if (env->ExceptionCheck()) throw std::invalid_argument("Invalid emboss placement");
        for (auto value : m) requireFinite(value);
        for (auto value : a) requireFinite(value);
        requirePositive(std::abs(a[0]));
        EmbossPlacement placement{gp_Pnt(m[3], m[7], m[11]),
                                  gp_Vec(m[0], m[4], m[8]),
                                  gp_Vec(m[1], m[5], m[9]),
                                  gp_Vec(m[2], m[6], m[10]),
                                  a[1],
                                  a[2],
                                  a[3],
                                  flip == JNI_TRUE};
        const auto source = lookup(id);
        const auto faces = embossFaces(env, *source, selected, tangentChain == JNI_TRUE);
        TopTools_ListOfShape tools;
        for (jsize i = 0; i < count; ++i) {
            auto t = static_cast<jintArray>(env->GetObjectArrayElement(types, i));
            auto l = static_cast<jintArray>(env->GetObjectArrayElement(loops, i));
            auto s = static_cast<jintArray>(env->GetObjectArrayElement(sizes, i));
            auto p = static_cast<jdoubleArray>(env->GetObjectArrayElement(parameters, i));
            if (env->ExceptionCheck()) throw std::runtime_error("Could not read emboss profile");
            auto profile = profileFace(curveWires(env, t, l, s, p, 0), 0);
            env->DeleteLocalRef(t);
            env->DeleteLocalRef(l);
            env->DeleteLocalRef(s);
            env->DeleteLocalRef(p);
            for (const auto& face : faces) appendEmbossTools(profile, face, placement, a[0], tools);
        }
        if (tools.IsEmpty())
            throw std::invalid_argument("Emboss profiles do not overlap the selected faces");
        auto result = a[0] > 0 ? embossBoolean<BRepAlgoAPI_Fuse>(*source, tools)
                               : embossBoolean<BRepAlgoAPI_Cut>(*source, tools);
        GProp_GProps before, after;
        BRepGProp::VolumeProperties(*source, before);
        BRepGProp::VolumeProperties(result, after);
        const double tolerance = Precision::Confusion();
        if ((after.Mass() - before.Mass()) * (a[0] > 0 ? 1 : -1) <=
            tolerance * tolerance * tolerance)
            throw std::runtime_error("Emboss did not change the body volume");
        return own(result);
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_profilePrism(
    JNIEnv* env, jclass, jintArray types, jintArray loops, jintArray sizes, jdoubleArray parameters,
    jdouble z, jdouble distance) {
    return guarded<jlong>(env, "constrained profile extrusion", 0, [&] {
        return own(profilePrism(env, types, loops, sizes, parameters, z, distance));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_revolveProfile(
    JNIEnv* env, jclass, jintArray types, jintArray loops, jintArray sizes, jdoubleArray parameters,
    jdoubleArray axis, jdouble start, jdouble sweep) {
    return guarded<jlong>(env, "profile revolution", 0, [&] {
        auto face = profileFace(curveWires(env, types, loops, sizes, parameters, 0), 0);
        return own(revolve(env, face, axis, start, sweep));
    });
}

JNIEXPORT jlong JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_revolveFace(
    JNIEnv* env, jclass, jlong id, jint index, jdoubleArray axis, jdouble start, jdouble sweep) {
    return guarded<jlong>(env, "face revolution", 0, [&] {
        const auto source = lookup(id);
        int current = 0;
        for (TopExp_Explorer it(*source, TopAbs_FACE); it.More(); it.Next(), ++current) {
            if (current == index)
                return own(revolve(env, TopoDS::Face(it.Current()), axis, start, sweep));
        }
        throw LocalizedDiagnostic{"geometry.revolve.planarFace"};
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
            auto face = profileFace(curveWires(env, t, l, s, p, 0), 0);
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
            const auto result = validFilletResult(operation.Shape());
            if (!result.IsNull()) return ownValidBRep(result);
            diagnoseFilletCorner(*source, operation, size, edges, indices);
            throw LocalizedDiagnostic{invalidBRepKey};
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

JNIEXPORT jdoubleArray JNICALL
Java_dev_voxelbrew_engine_geometry_NativeKernel_cylindricalFaces(JNIEnv* env, jclass, jlong id) {
    return guarded<jdoubleArray>(env, "cylindrical face query", nullptr, [&]() -> jdoubleArray {
        const auto shape = lookup(id);
        std::vector<jdouble> cylinders;
        int index = 0;
        for (TopExp_Explorer it(*shape, TopAbs_FACE); it.More(); it.Next(), ++index) {
            const auto face = TopoDS::Face(it.Current());
            const BRepAdaptor_Surface surface(face);
            if (surface.GetType() != GeomAbs_Cylinder) continue;
            const auto cylinder = surface.Cylinder();
            const auto axis = cylinder.Axis().Direction();
            const auto location = cylinder.Location().XYZ();
            const auto closest = location - axis.XYZ() * location.Dot(axis.XYZ());
            const bool inward = (face.Orientation() == TopAbs_REVERSED) != !cylinder.Direct();
            cylinders.insert(cylinders.end(),
                             {static_cast<double>(index), closest.X(), closest.Y(), closest.Z(),
                              axis.X(), axis.Y(), axis.Z(), cylinder.Radius(), inward ? 1.0 : 0.0});
        }
        auto result = env->NewDoubleArray(static_cast<jsize>(cylinders.size()));
        if (result && !cylinders.empty())
            env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(cylinders.size()),
                                      cylinders.data());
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

JNIEXPORT jobject JNICALL Java_dev_voxelbrew_engine_geometry_NativeKernel_tessellateWithStatus(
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
        const auto status = mesher.GetStatusFlags();
        // OCCT may flag a discrete wire as open yet still triangulate the entire solid.
        // The Java caller checks the cleaned mesh before accepting this warning.
        constexpr int openWireFlags = IMeshData_OpenWire | IMeshData_Outdated;
        const bool openWireWarning = (status & IMeshData_OpenWire) != 0;
        if (!mesher.IsDone() ||
            (status != IMeshData_NoError && (!openWireWarning || (status & ~openWireFlags) != 0)))
            throw std::runtime_error("meshing failed");
        std::vector<jdouble> vertices;
        std::vector<jint> indices, faces;
        jint faceIndex = 0;
        for (TopExp_Explorer it(shape, TopAbs_FACE); it.More(); it.Next(), ++faceIndex) {
            const auto face = TopoDS::Face(it.Current());
            TopLoc_Location location;
            const auto mesh = BRep_Tool::Triangulation(face, location);
            if (mesh.IsNull() || (openWireWarning && mesh->NbTriangles() == 0))
                throw std::runtime_error("face has no triangulation");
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
        if (!constructor) return nullptr;
        auto mesh = env->NewObject(type, constructor, points, triangles, faceIds);
        if (!mesh || env->ExceptionCheck()) return nullptr;
        auto resultType = env->FindClass("dev/voxelbrew/engine/geometry/NativeKernel$Tessellation");
        if (!resultType || env->ExceptionCheck()) return nullptr;
        auto resultConstructor =
            env->GetMethodID(resultType, "<init>", "(Ldev/voxelbrew/api/model/mesh/MeshData;Z)V");
        return resultConstructor ? env->NewObject(resultType, resultConstructor, mesh,
                                                  static_cast<jboolean>(openWireWarning))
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
