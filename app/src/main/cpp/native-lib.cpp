#include <jni.h>
#include <oboe/Oboe.h>

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_bedrock_blackmidi_MainActivity_initAudioEngine(JNIEnv* env, jobject thiz) {
    return JNI_TRUE;
}

}

