FROM --platform=linux/amd64 eclipse-temurin:17-jdk-jammy

ENV ANDROID_HOME=/opt/android-sdk \
    GRADLE_HOME=/opt/gradle/gradle-8.7 \
    GRADLE_USER_HOME=/root/.gradle

ENV PATH="${PATH}:${GRADLE_HOME}/bin:${ANDROID_HOME}/cmdline-tools/latest/bin:${ANDROID_HOME}/platform-tools:${ANDROID_HOME}/build-tools/34.0.0"

RUN apt-get update && \
    apt-get install -y --no-install-recommends curl unzip ca-certificates && \
    rm -rf /var/lib/apt/lists/*

# Install Android Command Line Tools, platform 34, and build-tools 34.0.0
RUN mkdir -p "${ANDROID_HOME}/cmdline-tools" && \
    curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" -o /tmp/cmdline-tools.zip && \
    unzip -q /tmp/cmdline-tools.zip -d /tmp/cmdline && \
    mv /tmp/cmdline/cmdline-tools "${ANDROID_HOME}/cmdline-tools/latest" && \
    rm -rf /tmp/cmdline-tools.zip /tmp/cmdline && \
    (yes || true) | sdkmanager --sdk_root="${ANDROID_HOME}" --licenses >/dev/null && \
    sdkmanager --sdk_root="${ANDROID_HOME}" "platform-tools" "platforms;android-34" "build-tools;34.0.0"

# Install Gradle 8.7
RUN curl -fsSL "https://services.gradle.org/distributions/gradle-8.7-bin.zip" -o /tmp/gradle.zip && \
    unzip -q /tmp/gradle.zip -d /opt/gradle && \
    rm /tmp/gradle.zip

# Deterministic local signing key so APK upgrades keep a consistent signature across rebuilds
RUN mkdir -p /root/.android && \
    keytool -genkeypair -noprompt \
      -keystore /root/.android/debug.keystore \
      -storepass android \
      -alias androiddebugkey \
      -keypass android \
      -keyalg RSA \
      -keysize 2048 \
      -validity 10000 \
      -dname "CN=Android Debug,O=Android,C=US"

WORKDIR /workspace

# Warm plugin & dependency cache before copying source files
COPY settings.gradle.kts build.gradle.kts gradle.properties /workspace/
COPY app/build.gradle.kts /workspace/app/
RUN gradle --no-daemon tasks >/dev/null

# Copy full project and run unit tests + release APK build + signature/manifest checks
COPY . /workspace
RUN gradle --no-daemon testDebugUnitTest assembleRelease && \
    apksigner verify --verbose --print-certs /workspace/app/build/outputs/apk/release/app-release.apk && \
    aapt2 dump badging /workspace/app/build/outputs/apk/release/app-release.apk | head -n 25
