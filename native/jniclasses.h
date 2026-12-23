// FindClass and NewObjectArray as ART has them. HotSpot's initialize the class; ART's leave that to whoever uses it. The
// difference is a deadlock when native code that holds a lock looks up a class whose initializer, on another thread,
// waits for that lock (issue 1131: React Native registers most of its natives so). Both JNI bridges (jnibridge.c,
// linux/jnibridge_linux.c) include this file. HotSpot's FromReflectedMethod and FromReflectedField still initialize.
// And GetFieldID, for the one field of the JDK's classes that apps' native code knows by ART's name.
#pragma once
#include <jni.h>
#include <string.h>

// The loader of the library whose JNI_OnLoad this thread runs, NULL when it runs none (nativeOnLoad sets it).
static __thread jobject onload_loader;

static struct {
  jclass elf_loader, array, file_descriptor;
  jmethodID find, new_array;  // ElfLoader.findFromNative, which picks the loader, and java.lang.reflect.Array.newInstance
  jclass(JNICALL *hotspot_find)(JNIEnv *, const char *);
  jfieldID(JNICALL *hotspot_field)(JNIEnv *, jclass, const char *, const char *);
} jni_classes;

static jclass JNICALL s_find_class(JNIEnv *env, const char *name) {
  // java/... is the same class for every loader, and no app code runs in its initializer: HotSpot's own, without the
  // calls into Java. So are nearly all the names the JDK's libraries, which share this table, look up.
  if (name && strncmp(name, "java/", 5)) {
    jstring n = (*env)->NewStringUTF(env, name);
    jclass found = n ? (*env)->CallStaticObjectMethod(env, jni_classes.elf_loader, jni_classes.find, onload_loader, n) : NULL;
    (*env)->DeleteLocalRef(env, n);
    if (found) return found;
  }
  return jni_classes.hotspot_find(env, name);
}

static jobjectArray JNICALL s_new_object_array(JNIEnv *env, jsize length, jclass of, jobject initial) {
  jobjectArray a = (*env)->CallStaticObjectMethod(env, jni_classes.array, jni_classes.new_array, of, length);
  for (jsize i = 0; a && initial && i < length; i++) (*env)->SetObjectArrayElement(env, a, i, initial);
  return a;
}

// The file descriptor's number in java.io.FileDescriptor is the field `descriptor` on Android and `fd` in the JDK. The
// NDK's AFileDescriptor_* do not need it, but libraries older than those (API 31), or without them, look it up.
static jfieldID JNICALL s_get_field_id(JNIEnv *env, jclass c, const char *name, const char *signature) {
  if (c && name && signature && !strcmp(name, "descriptor") && !strcmp(signature, "I") &&
      (*env)->IsSameObject(env, c, jni_classes.file_descriptor)) name = "fd";
  return jni_classes.hotspot_field(env, c, name, signature);
}

// Puts all three into table, a copy of HotSpot's. False, and the table is as it was, if anything is missing.
static int jni_classes_install(JNIEnv *env, jclass elf_loader, struct JNINativeInterface_ *table) {
  jclass array = (*env)->FindClass(env, "java/lang/reflect/Array"), fd = (*env)->FindClass(env, "java/io/FileDescriptor");
  if (!array || !fd ||
      !(jni_classes.find = (*env)->GetStaticMethodID(env, elf_loader, "findFromNative", "(Ljava/lang/ClassLoader;Ljava/lang/String;)Ljava/lang/Class;")) ||
      !(jni_classes.new_array = (*env)->GetStaticMethodID(env, array, "newInstance", "(Ljava/lang/Class;I)Ljava/lang/Object;")) ||
      !(jni_classes.elf_loader = (*env)->NewGlobalRef(env, elf_loader)) || !(jni_classes.array = (*env)->NewGlobalRef(env, array)) ||
      !(jni_classes.file_descriptor = (*env)->NewGlobalRef(env, fd))) return 0;
  jni_classes.hotspot_find = table->FindClass;
  jni_classes.hotspot_field = table->GetFieldID;
  table->FindClass = s_find_class;
  table->GetFieldID = s_get_field_id;
  table->NewObjectArray = s_new_object_array;
  return 1;
}
