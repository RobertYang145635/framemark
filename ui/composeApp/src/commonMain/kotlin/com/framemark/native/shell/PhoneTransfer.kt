package com.framemark.native.shell

import androidx.compose.runtime.Composable

/** The Android picker and the package-change workflow have no desktop equivalent. */
@Composable
internal expect fun rememberPhoneTransfer(
    store: PhoneProjectStore,
    busy: Boolean,
    beforeReopen: () -> Unit,
): (() -> Unit)?
