# The Rust library calls back into nothing, but its exported functions are
# bound by name to FipsNative's external methods: keep the class and names.
-keep class com.havenapp.fipsnode.FipsNative { *; }
