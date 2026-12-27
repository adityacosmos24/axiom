# Built from track-app/ (see docker-compose.yml): the Rust engine and the Kotlin server in one small image.
FROM rust:1-bookworm AS engine
WORKDIR /src
COPY core/Cargo.toml core/Cargo.lock ./
COPY core/src ./src
RUN cargo build --release --bin track-core

FROM eclipse-temurin:21-jdk AS server
WORKDIR /src
COPY server/gradlew server/build.gradle.kts server/settings.gradle.kts ./
COPY server/gradle ./gradle
RUN ./gradlew --no-daemon -q dependencies > /dev/null
COPY server/src ./src
RUN ./gradlew --no-daemon -q installDist

FROM eclipse-temurin:21-jre
RUN useradd --create-home --uid 10001 axiom && mkdir /data && chown axiom /data
COPY --from=engine /src/target/release/track-core /usr/local/bin/track-core
COPY --from=server /src/build/install/axiom-server /opt/axiom
COPY server/seed /opt/axiom/seed
ENV TRACK_CORE=/usr/local/bin/track-core SEED_DIR=/opt/axiom/seed
USER axiom
WORKDIR /opt/axiom
EXPOSE 8080
ENTRYPOINT ["/opt/axiom/bin/axiom-server"]
