package io.frankheat.gingersnap;

import java.util.Base64;

/** Fixed fixtures produced by the reference Python Brotli 1.1.0 encoder, quality 11. */
final class BrotliFixture {
    static final String CSS =
            (":root { --accent: #1565c0; }\nbody { font-family: sans-serif; color: blue; }\n.card { display: flex; padding: 16px; background-color: white; }\n")
                    .repeat(12);
    static final String LARGE_CSS =
            ":root{--accent:#1565c0}.card{padding:16px;color:blue;}".repeat(12000);

    static byte[] largeCss() {
        return Base64.getDecoder()
                .decode(
                        "Wz/jCVJ0bi2QcRIwYEvsWmVjNEcPoshHl4GNsXVFiZJlRH1mB+4rI9GlmD3geS6j7IhD659YO2E3AA==");
    }

    static byte[] css() {
        return Base64.getDecoder()
                .decode(
                        "G5sGyJwFduMy06FvL9HwYtKTtSDbCARa/IiSoIi9VAhjCxCoyQH7/Ra8UltABRR6gJ4ODk1WdCC6FqQ5wvDKHFCzQWpukHy+N0KeH3GowBQo36eN+8Pq68rGmsdV70gF7E9OCA==");
    }

    static byte[] gzipBr() {
        return Base64.getDecoder()
                .decode(
                        "C0uAH4sIAAAAAAACA+3OwQ7CIAyA4fueoolnjDtsB3iajsIkIiXA4hazdxeNj9Fj07/Npwtzgzcohda61DRcxmme7M3AOSxMR995Tk15fIZ4aKiYqqquBG/AcuSiYYmb++ZXi4V6T6HmiL310e0GMhKFtGoY59zHBe1jLbwlUv/71z203wMtGMEIRjCCEcw5fAA7oRLQnAYAAAM=");
    }
}
