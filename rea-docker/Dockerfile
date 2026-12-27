# REA + Ghidra 12.2 + JDK 25 for linux/arm64. Independent stages build in parallel.
FROM eclipse-temurin:25-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1 AS base

FROM base AS download
RUN apt-get update && apt-get install -y --no-install-recommends unzip && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:2c2cd776db3c1f6a097ba418922378ac3649cadd5e844a6f5f088ae628a7be67 \
    https://github.com/NationalSecurityAgency/ghidra/releases/download/Ghidra_12.2_build/ghidra_12.2_PUBLIC_20261016.zip /ghidra.zip
RUN unzip -q /ghidra.zip -d /opt && mv /opt/ghidra_12.2_PUBLIC /opt/ghidra && rm /ghidra.zip

FROM base AS toolchain
RUN apt-get update && apt-get install -y --no-install-recommends g++ make bison flex binutils && rm -rf /var/lib/apt/lists/*

# Official archives have no Linux arm64 decompiler, so compile the bundled source.
FROM toolchain AS decompiler
COPY --from=download /opt/ghidra/Ghidra/Features/Decompiler/src/decompile/cpp /src
WORKDIR /src
RUN make -j4 ghidra_opt ARCH_TYPE= OSDIR=linux_arm_64 \
 && readelf -h ghidra_opt | grep -E 'Machine:[[:space:]]+AArch64$'

FROM node:24-bookworm-slim@sha256:57701ab7c5e907b8a28c043c4ae5dad66156fc2016bc05602f07d688cf2c0202 AS rea
RUN npm install -g --ignore-scripts rea-agents@7.2.0

FROM base
RUN apt-get update && apt-get install -y --no-install-recommends procps && rm -rf /var/lib/apt/lists/* \
 && useradd --create-home --uid 10001 rea
COPY --from=rea /usr/local/bin/node /usr/local/bin/node
COPY --from=rea /usr/local/lib/node_modules/rea-agents /usr/local/lib/node_modules/rea-agents
RUN ln -s ../lib/node_modules/rea-agents/scripts/rea.mjs /usr/local/bin/rea
COPY --from=download /opt/ghidra /opt/ghidra
COPY --from=decompiler --chmod=755 /src/ghidra_opt /opt/ghidra/Ghidra/Features/Decompiler/os/linux_arm_64/decompile
ENV GHIDRA_INSTALL_DIR=/opt/ghidra JAVA_HOME=/opt/java/openjdk REA_ANALYSIS_PROVIDER=ghidra
USER rea
WORKDIR /home/rea
ENTRYPOINT ["rea"]
CMD ["mcp"]
