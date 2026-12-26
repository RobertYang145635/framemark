package com.framemark.native.shell

import androidx.compose.runtime.Composable

@Composable
internal actual fun rememberPhoneTransfer(
    store: PhoneProjectStore,
    busy: Boolean,
    beforeReopen: () -> Unit,
): (() -> Unit)? = null
