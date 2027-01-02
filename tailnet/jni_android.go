package main

/*
#cgo LDFLAGS: -llog
#include <stdlib.h>
#include <android/log.h>

static void hearth_log(const char *line) { __android_log_write(ANDROID_LOG_DEBUG, "HearthTailnet", line); }
*/
import "C"

import (
	"strings"
	"unsafe"
)

func init() { debugLog = logcat{} }

// logcat writes lines to Android's log.
type logcat struct{}

func (logcat) Write(b []byte) (int, error) {
	line := C.CString(strings.TrimRight(string(b), "\n"))
	defer C.free(unsafe.Pointer(line))
	C.hearth_log(line)
	return len(b), nil
}

// hearthCall answers one request from the app; jni_android.c has the Java side of it. The answer is malloc'ed,
// for the caller to free, and its length goes in outLen.
//
//export hearthCall
func hearthCall(in unsafe.Pointer, inLen C.int, outLen *C.int) unsafe.Pointer {
	out := call(C.GoBytes(in, inLen))
	*outLen = C.int(len(out))
	return C.CBytes(out)
}
