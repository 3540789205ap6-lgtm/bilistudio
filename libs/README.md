# 第三方二进制（构建用）

这些文件是构建时的依赖，已经从 Maven Central 下载并解包好，方便 `git clone` 后直接构建。
它们是未修改的上游产物（`lame-core.jar` 除外，见下）。

> `jni/` 下的原生库体积较大（约 17 MB），没有放进仓库。首次构建时 `build.sh`
> 会自动调用 `../fetch-deps.sh` 下载，也可以手动执行：`./fetch-deps.sh`。

| 文件 | 来源 | 许可 |
| --- | --- | --- |
| `shizuku-api.jar` | `dev.rikka.shizuku:api:13.1.5` | MIT |
| `shizuku-provider.jar` | `dev.rikka.shizuku:provider:13.1.5` | MIT |
| `shizuku-aidl.jar` | `dev.rikka.shizuku:aidl:13.1.5` | MIT |
| `vosk.jar` | `com.alphacephei:vosk-android:0.3.47` | Apache-2.0 |
| `jna.jar` | `net.java.dev.jna:jna:5.13.0` | Apache-2.0 / LGPL-2.1 |
| `jni/*/libvosk.so` | `vosk-android` 的 jniLibs | Apache-2.0 |
| `jni/*/libjnidispatch.so` | `jna` 的 jniLibs | Apache-2.0 |
| `lame-core.jar` | `de.sciss:jump3r:1.0.5` 重新打包 | LGPL-2.1+ |

## 重新生成 lame-core.jar

jump3r 里 `lowlevel/LameEncoder`、`LameDecoder` 和 CLI 的 `Main` 依赖 `javax.sound.sampled`，
Android 上没有，所以要剔除，只保留编码内核：

```bash
curl -LO https://repo1.maven.org/maven2/de/sciss/jump3r/1.0.5/jump3r-1.0.5.jar
unzip jump3r-1.0.5.jar 'de/sciss/jump3r/mp3/*' 'de/sciss/jump3r/mpg/*'
jar cf lame-core.jar de
```

源码在 `../third_party/jump3r-1.0.5-src/`，对应 Maven 的 `jump3r-1.0.5-sources.jar`。

## 其余原件

```bash
B=https://repo1.maven.org/maven2
curl -LO $B/dev/rikka/shizuku/api/13.1.5/api-13.1.5.aar
curl -LO $B/dev/rikka/shizuku/provider/13.1.5/provider-13.1.5.aar
curl -LO $B/dev/rikka/shizuku/aidl/13.1.5/aidl-13.1.5.aar
curl -LO $B/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar
curl -LO $B/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar
# 每个 aar 解包后：classes.jar → 上面的 *.jar，jni/<abi>/*.so → jni/<abi>/
```
