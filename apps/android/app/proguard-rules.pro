# Gson creates the wire DTOs reflectively. The JSON names are explicit, but the
# constructors, fields and SerializedName annotations must survive shrinking or
# release-only parsing would fail while debug builds keep working.
-keep class com.docworkspace.app.net.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
