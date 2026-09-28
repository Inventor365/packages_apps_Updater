/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.penguinos.updater.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** The see-through surface the updater's cards sit on, so the aurora gradient shows through. */
@Composable
fun Modifier.auroraGlass(shape: Shape): Modifier {
    val dark = isSystemInDarkTheme()
    return this
        .clip(shape)
        .background(Color.White.copy(alpha = if (dark) 0.12f else 0.45f), shape)
        .border(1.dp, Color.White.copy(alpha = if (dark) 0.18f else 0.6f), shape)
}
