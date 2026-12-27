#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#include <jni.h>
#include <shellapi.h>
#include <shobjidl.h>
#include <propkey.h>
#include <propvarutil.h>
#include <wrl/client.h>

#include <memory>
#include <new>
#include <string>
#include <string_view>

namespace {
using Microsoft::WRL::ComPtr;

std::wstring readString(JNIEnv *env, jstring value) {
    auto release = [env, value](const jchar *chars) { env->ReleaseStringChars(value, chars); };
    std::unique_ptr<const jchar, decltype(release)> chars(env->GetStringChars(value, nullptr),
                                                          release);
    if (!chars) return {};
    return std::wstring(chars.get(), chars.get() + env->GetStringLength(value));
}

HRESULT addTask(IObjectCollection *tasks, const wchar_t *launcher, const wchar_t *directory,
                const wchar_t *title, const wchar_t *argument) {
    ComPtr<IShellLinkW> link;
    HRESULT result =
        CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&link));
    if (FAILED(result)) return result;
    if (FAILED(result = link->SetPath(launcher))) return result;
    if (FAILED(result = link->SetWorkingDirectory(directory))) return result;
    if (FAILED(result = link->SetIconLocation(launcher, 0))) return result;
    if (FAILED(result = link->SetArguments(argument))) return result;

    ComPtr<IPropertyStore> properties;
    if (FAILED(result = link.As(&properties))) return result;
    PROPVARIANT value{};
    if (FAILED(result = InitPropVariantFromString(title, &value))) return result;
    result = properties->SetValue(PKEY_Title, value);
    PropVariantClear(&value);
    if (FAILED(result)) return result;
    if (FAILED(result = properties->Commit())) return result;
    return tasks->AddObject(link.Get());
}

HRESULT publishTasks(JNIEnv *env, const wchar_t *appId, const wchar_t *launcher,
                     const wchar_t *directory, jobjectArray titles, jobjectArray arguments) {
    ComPtr<IObjectCollection> tasks;
    HRESULT result = CoCreateInstance(CLSID_EnumerableObjectCollection, nullptr,
                                      CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&tasks));
    if (FAILED(result)) return result;
    jsize count = env->GetArrayLength(titles);
    for (jsize i = 0; i < count; ++i) {
        auto title = static_cast<jstring>(env->GetObjectArrayElement(titles, i));
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        auto titleText = readString(env, title);
        env->DeleteLocalRef(title);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        auto argument = static_cast<jstring>(env->GetObjectArrayElement(arguments, i));
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        auto argumentText = readString(env, argument);
        env->DeleteLocalRef(argument);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        result = addTask(tasks.Get(), launcher, directory, titleText.c_str(), argumentText.c_str());
        if (FAILED(result)) return result;
    }

    ComPtr<ICustomDestinationList> list;
    result =
        CoCreateInstance(CLSID_DestinationList, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&list));
    if (FAILED(result)) return result;
    if (FAILED(result = list->SetAppID(appId))) return result;
    UINT slots = 0;
    ComPtr<IObjectArray> removed;
    if (FAILED(result = list->BeginList(&slots, IID_PPV_ARGS(&removed)))) return result;
    // User tasks are application commands. Removed destinations only apply to document entries.
    result = list->AddUserTasks(tasks.Get());
    if (SUCCEEDED(result)) result = list->CommitList();
    if (FAILED(result)) list->AbortList();
    return result;
}

struct Apartment {
    ~Apartment() { CoUninitialize(); }
};

struct ArgumentsDeleter {
    void operator()(LPWSTR *arguments) const { LocalFree(arguments); }
};
}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_dev_voxelbrew_gui_WindowsJumpList_setProcessAppId(JNIEnv *env, jclass, jstring appId) {
    try {
        auto id = readString(env, appId);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        return SetCurrentProcessExplicitAppUserModelID(id.c_str());
    } catch (const std::bad_alloc &) {
        return E_OUTOFMEMORY;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_dev_voxelbrew_gui_WindowsJumpList_commandLineArguments(JNIEnv *env, jclass) {
    try {
        int count = 0;
        std::unique_ptr<LPWSTR, ArgumentsDeleter> arguments(
            CommandLineToArgvW(GetCommandLineW(), &count));
        if (!arguments || count < 1) return nullptr;
        auto stringClass = env->FindClass("java/lang/String");
        if (stringClass == nullptr) return nullptr;
        auto result = env->NewObjectArray(count - 1, stringClass, nullptr);
        if (result == nullptr) return nullptr;
        for (int i = 1; i < count; ++i) {
            std::wstring_view argument(arguments.get()[i]);
            std::basic_string<jchar> utf16(argument.begin(), argument.end());
            auto value = env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
            if (value == nullptr) return nullptr;
            env->SetObjectArrayElement(result, i - 1, value);
            env->DeleteLocalRef(value);
            if (env->ExceptionCheck()) return nullptr;
        }
        return result;
    } catch (const std::bad_alloc &) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jint JNICALL Java_dev_voxelbrew_gui_WindowsJumpList_publish(
    JNIEnv *env, jclass, jstring appId, jstring launcher, jstring directory, jobjectArray titles,
    jobjectArray arguments) {
    try {
        auto id = readString(env, appId);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        auto target = readString(env, launcher);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        auto workingDirectory = readString(env, directory);
        if (env->ExceptionCheck()) return E_OUTOFMEMORY;
        HRESULT result = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
        if (FAILED(result)) return result;
        Apartment apartment;
        return publishTasks(env, id.c_str(), target.c_str(), workingDirectory.c_str(), titles,
                            arguments);
    } catch (const std::bad_alloc &) {
        return E_OUTOFMEMORY;
    }
}
