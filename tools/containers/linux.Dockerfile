FROM ubuntu:22.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates git curl unzip zip xz-utils python3 python3-venv build-essential \
    cmake ninja-build patchelf file desktop-file-utils libgl1-mesa-dev libegl1 zlib1g-dev \
    libxkbcommon-x11-0 libxkbcommon-dev libfontconfig1 libdbus-1-3 libxcb-cursor0 \
    libxcb-icccm4 libxcb-image0 libxcb-keysyms1 libxcb-randr0 libxcb-render-util0 \
    libxcb-shape0 libxcb-xinerama0 libxcb-xkb1 libxcb-xfixes0 libwayland-client0 \
    libwayland-cursor0 libwayland-egl1 && rm -rf /var/lib/apt/lists/*
RUN python3 -m venv /opt/aqt && /opt/aqt/bin/pip install 'aqtinstall==3.3.0' \
    && /opt/aqt/bin/aqt install-qt linux desktop 6.8.3 linux_gcc_64 -O /opt/limcore-qt
# Official Node archive; verify against the release's checksums before extraction.
RUN curl -fL --retry 3 https://nodejs.org/dist/v22.14.0/node-v22.14.0-linux-x64.tar.xz -o /tmp/node.tar.xz \
    && curl -fL --retry 3 https://nodejs.org/dist/v22.14.0/SHASUMS256.txt -o /tmp/node-sha \
    && expected=$(awk '$2 == "node-v22.14.0-linux-x64.tar.xz" {print $1}' /tmp/node-sha) \
    && test -n "$expected" && echo "$expected  /tmp/node.tar.xz" | sha256sum -c - \
    && tar -xJf /tmp/node.tar.xz --strip-components=1 -C /usr/local \
    && npm install --global pnpm@10.28.0 && rm /tmp/node.tar.xz /tmp/node-sha
ENV GOTOOLCHAIN=go1.27.1 LIMCORE_QT=/opt/limcore-qt/6.8.3/gcc_64
COPY scripts/install-go.sh /tmp/install-go.sh
RUN bash /tmp/install-go.sh && rm /tmp/install-go.sh
ENV PATH=/opt/limcore-go/bin:$PATH
# Ubuntu 22.04 ships CMake 3.22; the project needs 3.24+.
RUN /opt/aqt/bin/pip install 'cmake==3.31.6' && ln -sf /opt/aqt/bin/cmake /usr/local/bin/cmake
WORKDIR /src
CMD ["bash", "scripts/build-agent.sh", "linux"]
