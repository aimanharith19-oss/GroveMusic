package com.grove.music

import java.io.File

/** make the folder; a failure is written to the log instead of passing silently */
fun File.ensureDir(): File { if (!isDirectory && !mkdirs()) android.util.Log.w("Mosaic", "couldn't create folder $this"); return this }

/** delete the file; a failure is written to the log instead of passing silently */
fun File.deleteOrLog() { if (exists() && !delete()) android.util.Log.w("Mosaic", "couldn't delete $this") }
