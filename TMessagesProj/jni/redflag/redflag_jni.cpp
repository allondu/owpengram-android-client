/*
 * redFlag: JNI bridge for the optional Rust wake engine.
 *
 * The Rust library keeps the socket supervisor; this file only owns the JNI
 * callback so the Rust worker can post a Runnable back to Java. It is compiled
 * into libtmessages.49.so together with the rest of the native code, and only
 * when prebuild/lib/<abi>/libowpengram_redflag.a exists (see CMakeLists.txt).
 */

#include <jni.h>
#include <pthread.h>
#include <stdint.h>

#include "redflag.h"

namespace {

JavaVM *g_vm = nullptr;
jobject g_callback = nullptr;
jmethodID g_run_method = nullptr;
pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;

/* Called by the Rust engine thread. Attaches that thread to the JVM if needed
 * and runs the Java callback, which posts to the UI thread itself. */
void redflag_wake(void * /*userdata*/) {
    if (g_vm == nullptr) {
        return;
    }
    JNIEnv *env = nullptr;
    bool attached = false;
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return;
        }
        attached = true;
    }

    jobject callback = nullptr;
    jmethodID run = nullptr;
    pthread_mutex_lock(&g_lock);
    if (g_callback != nullptr) {
        callback = env->NewLocalRef(g_callback);
        run = g_run_method;
    }
    pthread_mutex_unlock(&g_lock);

    if (callback != nullptr && run != nullptr) {
        env->CallVoidMethod(callback, run);
    }
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
    }
    if (callback != nullptr) {
        env->DeleteLocalRef(callback);
    }
    if (attached) {
        g_vm->DetachCurrentThread();
    }
}

/* Clears the Java callback. The Rust engine may still be winding down, but the
 * wake bridge then sees a null callback and does nothing. */
void clear_callback(JNIEnv *env) {
    pthread_mutex_lock(&g_lock);
    jobject callback = g_callback;
    g_callback = nullptr;
    g_run_method = nullptr;
    pthread_mutex_unlock(&g_lock);
    if (callback != nullptr && env != nullptr) {
        env->DeleteGlobalRef(callback);
    }
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_org_telegram_messenger_RedFlagNative_nativeStart(
        JNIEnv *env, jclass, jstring host, jint port, jobject callback) {
    if (env == nullptr || host == nullptr || callback == nullptr || port <= 0) {
        return JNI_FALSE;
    }
    const char *chars = env->GetStringUTFChars(host, nullptr);
    if (chars == nullptr) {
        return JNI_FALSE;
    }
    jsize length = env->GetStringUTFLength(host);
    jclass callback_class = env->GetObjectClass(callback);
    jmethodID run = callback_class != nullptr
                    ? env->GetMethodID(callback_class, "run", "()V")
                    : nullptr;
    if (run == nullptr) {
        env->ReleaseStringUTFChars(host, chars);
        if (callback_class != nullptr) {
            env->DeleteLocalRef(callback_class);
        }
        return JNI_FALSE;
    }

    env->GetJavaVM(&g_vm);
    clear_callback(env);
    jobject global = env->NewGlobalRef(callback);
    pthread_mutex_lock(&g_lock);
    g_callback = global;
    g_run_method = run;
    pthread_mutex_unlock(&g_lock);

    int32_t result = redflag_start(
            reinterpret_cast<const uint8_t *>(chars),
            static_cast<size_t>(length),
            static_cast<uint16_t>(port),
            redflag_wake,
            nullptr);

    env->ReleaseStringUTFChars(host, chars);
    env->DeleteLocalRef(callback_class);
    if (result != 0) {
        clear_callback(env);
    }
    return result == 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_org_telegram_messenger_RedFlagNative_nativeStop(JNIEnv *env, jclass) {
    clear_callback(env);
    redflag_stop();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_org_telegram_messenger_RedFlagNative_nativeIsRunning(JNIEnv *, jclass) {
    return redflag_is_running() != 0 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_telegram_messenger_RedFlagNative_nativeLastWakeMillis(JNIEnv *, jclass) {
    return static_cast<jlong>(redflag_last_wake_millis());
}

extern "C" JNIEXPORT jlong JNICALL
Java_org_telegram_messenger_RedFlagNative_nativeWakeCount(JNIEnv *, jclass) {
    return static_cast<jlong>(redflag_wake_count());
}
