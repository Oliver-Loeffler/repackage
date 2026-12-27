# Repackage with everything it needs on Rocky Linux 10. Run "mvn package" first, see README.md.

# Builds the newer wixl that some features need, see README.md.
FROM docker.io/rockylinux/rockylinux:10 AS msitools
RUN dnf -y install dnf-plugins-core && dnf config-manager --set-enabled crb && dnf -y install \
    git-core meson ninja-build gcc vala bison perl-interpreter gettext glib2-devel gobject-introspection-devel \
    libgsf-devel libgcab1-devel libxml2-devel
COPY scripts/build-msitools.sh /
RUN sh /build-msitools.sh --native --prefix /opt/msitools

FROM docker.io/rockylinux/rockylinux:10
RUN dnf -y install java-25-openjdk-headless libgsf libgcab1 libxml2 binutils librsvg2-tools && dnf clean all
COPY --from=msitools /opt/msitools /opt/msitools
COPY target/quarkus-app /opt/repackage
# Without a UTF-8 locale, files with names like "ü.txt" cannot be stored.
ENV LC_ALL=C.UTF-8 REPACKAGE_MSITOOLS_HOME=/opt/msitools QUARKUS_HTTP_HOST=0.0.0.0
EXPOSE 8080
CMD ["java", "-jar", "/opt/repackage/quarkus-run.jar"]
