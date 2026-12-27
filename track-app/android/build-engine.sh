#!/bin/sh
# Builds the Rust engine for phones and puts it where the app build picks it up. Usage: build-engine.sh NDK_DIR
set -eu
here=$(cd "$(dirname "$0")" && pwd); bin="$1/toolchains/llvm/prebuilt/$(uname | tr 'A-Z' 'a-z')-x86_64/bin"
if command -v brew >/dev/null && [ -d "$(brew --prefix)/opt/rustup/bin" ]; then PATH="$(brew --prefix)/opt/rustup/bin:$PATH"; fi
build() { # rust target, clang name, Android ABI
  var=$(echo "$1" | tr 'a-z-' 'A-Z_'); export "CARGO_TARGET_${var}_LINKER=$bin/${2}26-clang"
  cargo build --release --lib --target "$1" --manifest-path "$here/../core/Cargo.toml"
  mkdir -p "$here/app/src/main/jniLibs/$3"; cp "$here/../core/target/$1/release/libtrack_core.so" "$here/app/src/main/jniLibs/$3/"
}
build aarch64-linux-android aarch64-linux-android arm64-v8a
build armv7-linux-androideabi armv7a-linux-androideabi armeabi-v7a
build x86_64-linux-android x86_64-linux-android x86_64
