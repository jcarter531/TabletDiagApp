package com.tabletdiag

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource

/** Shared scalable branding for the sidebar and splash. */
@Composable
fun StudioBoxEmblem(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.ic_launcher_foreground),
        contentDescription = "StudioBox metallic shield, illuminated cube and orbital ring",
        modifier = modifier
    )
}
