#!/bin/sh
# Builds msitools (wixl, msibuild, msiinfo) from the upstream sources, for features that are newer than the packages of
# the distributions. Upstream does not publish binaries for Linux.
#
# Nothing is installed in the system. Repackage uses the result automatically if it is in the default directory.
set -eu

REPOSITORY=https://gitlab.gnome.org/GNOME/msitools.git
# Tested with Repackage. Any newer revision can be used with --ref.
REF=c3a27719a83e138d31304078a3efcbd16d514f7d
PREFIX=${REPACKAGE_MSITOOLS_HOME:-$HOME/.local/share/repackage/msitools}
MODE=auto

FEDORA_PACKAGES="git-core meson ninja-build gcc vala bison perl-interpreter gettext glib2-devel
  gobject-introspection-devel libgsf-devel libgcab1-devel libxml2-devel"
DEBIAN_PACKAGES="git ca-certificates meson ninja-build gcc valac bison perl gettext libglib2.0-dev
  libgirepository1.0-dev gobject-introspection libgsf-1-dev libgcab-dev libxml2-dev"

usage() {
  cat <<EOF
Usage: $0 [--prefix DIRECTORY] [--ref REVISION] [--native | --container]

  --prefix     where to install (default: $PREFIX)
  --ref        commit, tag or branch of msitools (default: $REF)
  --native     build with the tools of this system
  --container  build in a container with the same distribution, using podman or docker
               (default: only if the packages for --native are missing)

Packages for --native:
  Fedora:          $(echo $FEDORA_PACKAGES)
  Debian, Ubuntu:  $(echo $DEBIAN_PACKAGES)
EOF
}

while [ $# -gt 0 ]; do
  case $1 in
    --prefix) PREFIX=${2:?}; shift ;;
    --ref) REF=${2:?}; shift ;;
    --native) MODE=native ;;
    --container) MODE=container ;;
    -h | --help) usage; exit ;;
    *) usage >&2; exit 2 ;;
  esac
  shift
done

can_build() {
  for tool in git meson ninja cc valac bison perl g-ir-scanner pkg-config; do
    command -v $tool >/dev/null || return 1
  done
  pkg-config --exists libgsf-1 libgcab-1.0 libxml-2.0 gio-2.0
}

# wixl can write several cabinets, but refuses files for any other than the first one. MSITOOLS.md describes the change.
apply_patch() {
  cat >several-cabinets.patch <<'EOF'
diff --git a/tools/wixl/builder.vala b/tools/wixl/builder.vala
index d2a9155..2b26139 100644
--- a/tools/wixl/builder.vala
+++ b/tools/wixl/builder.vala
@@ -372,6 +372,15 @@ namespace Wixl {
         private void build_cabinet () throws GLib.Error {
             var sequence = 0;
 
+            var disks = new GenericSet<string> (str_hash, str_equal);
+            foreach (var m in medias)
+                disks.add (m.Id);
+            foreach (var rec in db.table_file.records) {
+                var f = rec.get_data<WixFile> ("wixfile");
+                if (!disks.contains (f.DiskId))
+                    throw new Wixl.Error.FAILED ("file %s: no Media with the Id '%s'", f.Id, f.DiskId);
+            }
+
             foreach (var m in medias) {
                 var folder = new GCab.Folder (GCab.Compression.MSZIP);
 
@@ -1294,7 +1303,6 @@ namespace Wixl {
 
         public override void visit_file (WixFile file) throws GLib.Error {
             file.DiskId = file.DiskId ?? "1";
-            return_if_fail (file.DiskId == "1");
 
             // a File without an Id gets its file name, which may be taken
             if (!file_ids.add (file.Id))
EOF
  if git apply several-cabinets.patch; then
    echo "Applied the patch for several cabinets"
  else
    echo "WARNING: the patch for several cabinets does not fit to this revision. If the revision does not have the" \
      "feature itself, Repackage cannot build very large installers." >&2
  fi
  rm several-cabinets.patch
}

build_native() {
  sources=$(mktemp -d)
  trap 'rm -rf "$sources"' EXIT
  git clone --quiet "$REPOSITORY" "$sources"
  cd "$sources"
  git checkout --quiet "$REF"
  git submodule --quiet update --init --recursive
  apply_patch
  # The tools have to find their library without LD_LIBRARY_PATH.
  LDFLAGS="-Wl,-rpath,$PREFIX/lib" meson setup _build --prefix "$PREFIX" --libdir lib --buildtype release
  meson compile -C _build
  meson install -C _build --quiet
}

build_in_container() {
  engine=$(command -v podman || command -v docker) || {
    echo "Neither the packages for the build nor podman or docker are installed, see $0 --help" >&2
    exit 1
  }
  # The result uses the libraries of this system, so it has to be built with the same versions.
  . /etc/os-release
  case $ID in
    fedora)
      image=registry.fedoraproject.org/fedora:$VERSION_ID
      install="dnf install -y -q --setopt=install_weak_deps=False $(echo $FEDORA_PACKAGES)" ;;
    debian | ubuntu)
      image=docker.io/library/$ID:$VERSION_CODENAME
      install="apt-get update -qq && apt-get install -y -qq --no-install-recommends $(echo $DEBIAN_PACKAGES)" ;;
    *)
      echo "Building in a container is not supported on $ID, see $0 --help for the packages" >&2
      exit 1 ;;
  esac
  script=$(cd "$(dirname "$0")" && pwd)/$(basename "$0")
  mkdir -p "$PREFIX"
  owner=0:0 # with rootless podman this is the current user
  [ "$(basename "$engine")" = podman ] && [ "$(id -u)" -ne 0 ] || owner=$(id -u):$(id -g)
  # The prefix must have the same path in the container, because it becomes part of the binaries. Without the label
  # option, SELinux would deny the access.
  "$engine" run --rm --security-opt label=disable -v "$PREFIX:$PREFIX" -v "$script:/build-msitools.sh:ro" "$image" \
    sh -euc "$install; sh /build-msitools.sh --native --prefix '$PREFIX' --ref '$REF'; chown -R $owner '$PREFIX'"
}

case $PREFIX in
  /*) ;;
  *) PREFIX=$(pwd)/$PREFIX ;;
esac
if [ $MODE = native ] || { [ $MODE = auto ] && can_build; }; then
  build_native
else
  build_in_container
fi

echo "Installed wixl $("$PREFIX/bin/wixl" --version) in $PREFIX"
