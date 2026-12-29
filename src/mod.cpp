#include <android/log.h>
#include <jni.h>
#include <string>

#include "pl/Mod.hpp"
#include "pl/ModMenu.hpp"
#include "dex_data.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "LeviBrowser", __VA_ARGS__)

namespace {

constexpr const char *kModule = "levibrowser";
constexpr const char *kButton = "levibrowser_button";

class BrowserMod {
public:
    bool load(pl::mod::ModContext &context) {
        mVm = context.javaVm();
        mModId = context.id();
        return true;
    }

    bool enable() {
        bool module = pl::modmenu::ModuleBuilder(kModule, "LeviBrowser")
                          .description("In-game web browser by cihuyy")
                          .modId(mModId)
                          .onToggle([this](std::string_view, bool on) { call(on ? "open" : "closeAll"); })
                          .registerModule();
        pl::modmenu::ButtonBuilder(kButton, "New Web Window")
            .moduleId(kModule)
            .modId(mModId)
            .label("+WEB")
            .behavior(pl::modmenu::ButtonBehavior::Click)
            .onEvent([this](std::string_view, pl::modmenu::ButtonEvent event, float) {
                if (event == pl::modmenu::ButtonEvent::Click) call("newWindow");
            })
            .registerButton();
        return module;
    }

    bool disable() {
        call("closeAll");
        pl::modmenu::unregisterButton(kButton);
        pl::modmenu::unregisterModule(kModule);
        return true;
    }

private:
    JavaVM *mVm{};
    std::string mModId;
    jclass mClass{};

    static bool failed(JNIEnv *env) {
        if (!env->ExceptionCheck()) return false;
        env->ExceptionDescribe();
        env->ExceptionClear();
        return true;
    }

    // Loads the Java class from the dex embedded in this library.
    bool loadClass(JNIEnv *env) {
        if (mClass) return true;
        jclass loaderClass = env->FindClass("java/lang/ClassLoader");
        if (failed(env)) return false;
        jmethodID getSystem = env->GetStaticMethodID(loaderClass, "getSystemClassLoader",
                                                     "()Ljava/lang/ClassLoader;");
        jobject parent = env->CallStaticObjectMethod(loaderClass, getSystem);
        jclass dexClass = env->FindClass("dalvik/system/InMemoryDexClassLoader");
        if (failed(env)) return false;
        jmethodID ctor = env->GetMethodID(dexClass, "<init>",
                                          "(Ljava/nio/ByteBuffer;Ljava/lang/ClassLoader;)V");
        jobject buffer = env->NewDirectByteBuffer(const_cast<unsigned char *>(kDex), sizeof(kDex));
        jobject loader = env->NewObject(dexClass, ctor, buffer, parent);
        if (failed(env)) return false;
        jmethodID load = env->GetMethodID(loaderClass, "loadClass",
                                          "(Ljava/lang/String;)Ljava/lang/Class;");
        jstring name = env->NewStringUTF("com.browsermod.BrowserWindow");
        jobject cls = env->CallObjectMethod(loader, load, name);
        if (failed(env) || !cls) return false;
        mClass = static_cast<jclass>(env->NewGlobalRef(cls));
        return true;
    }

    void call(const char *method) {
        if (!mVm) return;
        JNIEnv *env = nullptr;
        bool attached = false;
        if (mVm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) {
            if (mVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
            attached = true;
        }
        if (env && env->PushLocalFrame(16) == 0) {
            if (loadClass(env)) {
                jmethodID id = env->GetStaticMethodID(mClass, method, "()V");
                if (id) env->CallStaticVoidMethod(mClass, id);
                failed(env);
            } else {
                LOGE("failed to load the Java UI");
            }
            env->PopLocalFrame(nullptr);
        }
        if (attached) mVm->DetachCurrentThread();
    }
};

BrowserMod gMod;

} // namespace

PL_REGISTER_MOD(BrowserMod, gMod)
