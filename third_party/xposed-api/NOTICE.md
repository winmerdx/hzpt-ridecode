# third_party/xposed-api

编译期 API 存根（stub），**不参与 APK 打包**——构建脚本只把它们放在 `javac` / `d8` 的 classpath 上，
并由 `scripts/verify.py` 机器化断言 APK 内 `de/robv/*` 与 `io/github/libxposed/*` 的类定义数为 0。

| 文件 | 来源 | 用途 |
| --- | --- | --- |
| `xposed-api-legacy-82.jar` | XposedBridgeAPI 82（`de.robv.android.xposed`） | legacy 入口 `LegacyEntry` 的编译类型 |
| `api-102.0.0.jar` | `io.github.libxposed:api:102.0.0` | modern 入口 `ModernEntry` / `HookApi` 的编译类型 |
| `interface-102.0.0.jar` | `io.github.libxposed:interface:102.0.0` | 同上（接口定义） |

上游发布物原样存放，版权归各自作者所有，许可证与版本信息请见各上游项目。放在仓库里是为了让
CI 构建不依赖外部仓库可达性与构件打包形式（libxposed 在 Maven Central 上只发布 `.aar`）。
