#ifndef MXDOSBOX_JNI_H
#define MXDOSBOX_JNI_H

#include <jni.h>

#ifdef __cplusplus
extern "C" {
#endif

// Upstream DOSBox-X Android entry point exported by patched src/gui/sdlmain.cpp
// See native/patches/0001-android-entry-and-paths.patch for details.
#ifdef MXDOSBOX_HAS_CORE
int dosbox_x_android_main(int argc, char** argv);
void dosbox_x_android_request_shutdown(void);
void dosbox_x_android_set_paused(int paused);
#endif

#ifdef __cplusplus
}
#endif

#endif // MXDOSBOX_JNI_H
