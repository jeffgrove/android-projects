package com.jeffgrove.jeepdashboard

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import java.util.Locale

/** Shared by all pages, including diagnostic sensor tables. */
fun parameterTitle(label: String, unit: String = ""): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(label) }
    if (unit.isNotEmpty()) {
        withStyle(SpanStyle(fontWeight = FontWeight.Normal)) {
            append(" (${unit.lowercase(Locale.US)})")
        }
    }
}
