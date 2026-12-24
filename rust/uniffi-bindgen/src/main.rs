//! Host tool: generates the Kotlin bindings from the built bridge library (library mode).
//! Run by the Gradle task `generateUniffiBindings`; see docs/BUILD.md.
fn main() {
    uniffi::uniffi_bindgen_main()
}
