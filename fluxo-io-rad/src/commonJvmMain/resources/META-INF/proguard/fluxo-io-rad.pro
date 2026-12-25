# AtomicFU finds its volatile fields by name. It refers to their classes directly, so those may be renamed.
-keepclassmembernames class fluxo.io.** {
  volatile <fields>;
}
