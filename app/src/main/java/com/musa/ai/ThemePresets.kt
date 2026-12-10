package com.musa.ai

import androidx.compose.ui.graphics.Color

/** Original Musa theme presets inspired by modern agent apps. */
enum class MusaThemePreset(val labelAr: String, val seed: Color) {
    OCEAN("محيط", Color(0xFF0B6E99)),
    FOREST("غابة", Color(0xFF1B7A4D)),
    SUNSET("غروب", Color(0xFFD96C33)),
    VIOLET("بنفسجي", Color(0xFF6C4BD8)),
    ROSE("وردي", Color(0xFFC94F7C)),
    GRAPHITE("جرافيت", Color(0xFF455A64))
}

enum class PhoneControlTier(val labelAr: String) {
    CONFIRM_EACH("تأكيد كل خطوة"),
    CONFIRM_SENSITIVE("تأكيد الحساس فقط"),
    TRUSTED("موثوق مع إيقاف فوري")
}
