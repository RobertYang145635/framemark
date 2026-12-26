package com.framemark.native.product

import com.framemark.native.product.backup.BackupWorkspace
import com.framemark.native.product.backup.BackupWorkspaces

import android.content.Context
import android.os.Environment

internal fun Context.backupWorkspaces() = BackupWorkspaces(
    BackupWorkspace.original(filesDir, getExternalFilesDir(Environment.DIRECTORY_PICTURES)),
)
