# The app has no libraries and uses no reflection. Android's own rules keep every component named in
# AndroidManifest.xml (activity, services, job, tile, widget).
# Keep file names and line numbers so a crash in diagnostics.log still points at the right place.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
