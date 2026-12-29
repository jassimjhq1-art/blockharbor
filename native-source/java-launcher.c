#include <dlfcn.h>
#include <jni.h>
#include <malloc.h>
#include <stdio.h>

typedef int (*launch_function)(
    int, char **, int, const char **, int, const char **, const char *,
    const char *, const char *, const char *, jboolean, jboolean, jboolean, jint
);

int main(int argc, char **argv) {
#if defined(__aarch64__) && defined(M_BIONIC_SET_HEAP_TAGGING_LEVEL)
    // The Android OpenJDK port exchanges raw addresses with native libraries.
    // Apply Android's documented compatibility setting only to this JVM child.
    mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE);
#endif
    void *jli = dlopen("libjli.so", RTLD_NOW | RTLD_GLOBAL);
    if (!jli) {
        fprintf(stderr, "Java runtime: %s\n", dlerror());
        return 1;
    }
    launch_function launch = (launch_function)dlsym(jli, "JLI_Launch");
    if (!launch) {
        fprintf(stderr, "Java launcher: %s\n", dlerror());
        return 1;
    }
    return launch(argc, argv, 0, NULL, 0, NULL, "Block Harbor Android Java",
        "OpenJDK", "java", "openjdk", JNI_FALSE, JNI_FALSE, JNI_FALSE, 0);
}
