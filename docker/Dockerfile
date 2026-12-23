# Packs the released Linux archives; the build context is the directory that holds them. See RELEASE.md.
FROM scratch AS amd64
ADD mokksy-*-linux-x86_64.tar.gz /

FROM scratch AS arm64
ADD mokksy-*-linux-aarch64.tar.gz /

FROM ${TARGETARCH}
USER 65532:65532
EXPOSE 4242
# as PID 1 the server ignores SIGTERM, and it has no state to save
STOPSIGNAL SIGKILL
ENTRYPOINT ["/mokksy", "--host", "0.0.0.0"]
