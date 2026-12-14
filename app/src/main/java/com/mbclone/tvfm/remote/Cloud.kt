package com.mbclone.tvfm.remote

import android.content.Context
import java.io.IOException

/** Builds the right [RFs] for a saved connection. */
object Remotes {
    fun open(ctx: Context, c: Conn): RFs {
        val pw = Secrets.dec(c.pass)
        return when (c.type) {
            Types.FTP -> FsFtp(c, pw, false)
            Types.FTPS -> FsFtp(c, pw, true)
            Types.SFTP -> FsSftp(c, pw)
            Types.SMB -> FsSmb(c, pw)
            Types.WEBDAV -> FsWebDav(c, pw)
            else -> throw IOException("Unknown connection type")
        }
    }
}
