// Gemini gap-closure f11 (block 24), verbatim.
// Requires `aidl = true` inside buildFeatures in app/build.gradle.kts
// (parent integration; not enabled in the staged gradle yet).
package com.musa.ai.shizuku;

interface IMusaShizukuDiagService {
    String runReadOnlyDiagnostic(String diagId);
    void destroy() = 16777114;
}
