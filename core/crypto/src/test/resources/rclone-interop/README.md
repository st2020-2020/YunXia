# rclone interop fixtures

Produced by the official rclone v1.76.1 (Windows amd64, SHA-256 verified) from the files in `plain/`:

```
rclone copy plain ":crypt,remote='<dir>',password='<obscured>',password2='<obscured>'<options>:"
```

| Directory | password | password2 (salt) | Options |
|---|---|---|---|
| `standard/` | `yunxia-interop-test` | `s4ltV4lue-0123` | defaults (standard names, directory names encrypted) |
| `standard-plaindirs/` | `yunxia-interop-test` | `s4ltV4lue-0123` | `directory_name_encryption=false` |
| `off/` | `yunxia-interop-test` | `s4ltV4lue-0123` | `filename_encryption=off` |
| `default-salt/` | `nosalt-password` | *(empty → rclone's built-in salt)* | defaults |

These are test-only passwords. Ciphertexts use random nonces, so regenerating changes the bytes but not the
decrypted results.
