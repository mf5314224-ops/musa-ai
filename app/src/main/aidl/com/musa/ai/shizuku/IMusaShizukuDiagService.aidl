package com.musa.ai.shizuku;

interface IMusaShizukuDiagService {
    void destroy() = 16777114;
    String runReadOnlyDiagnostic(String diagId) = 1;
}
