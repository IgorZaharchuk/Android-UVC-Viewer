#!/usr/bin/env bash
set -euo pipefail

readonly VERSION="3.6.0"
readonly UPSTREAM_COMMIT="09df386a46e6aef22e4a020105246b2c9805ed05"
readonly ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
readonly WORK_DIR="${RUNNER_TEMP:-/tmp}/android-usb-camera-${VERSION}-${UPSTREAM_COMMIT}"
readonly ARCHIVE="${RUNNER_TEMP:-/tmp}/android-usb-camera-${VERSION}-${UPSTREAM_COMMIT}.tar.gz"

if [[ -f "${ROOT_DIR}/uvc/libausbc/build.gradle" &&
      -f "${ROOT_DIR}/uvc/libuvc/build.gradle" &&
      -f "${ROOT_DIR}/uvc/libnative/build.gradle" ]]; then
    echo "AndroidUSBCamera ${VERSION} already prepared."
    exit 0
fi

rm -rf "${WORK_DIR}" "${ROOT_DIR}/uvc"
mkdir -p "${WORK_DIR}" "${ROOT_DIR}/uvc"
curl --fail --location --silent --show-error \
    "https://github.com/ernestp/AndroidUSBCamera/archive/${UPSTREAM_COMMIT}.tar.gz" \
    --output "${ARCHIVE}"
tar -xzf "${ARCHIVE}" --strip-components=1 -C "${WORK_DIR}"

cp -a "${WORK_DIR}/libausbc" "${ROOT_DIR}/uvc/"
cp -a "${WORK_DIR}/libuvc" "${ROOT_DIR}/uvc/"
cp -a "${WORK_DIR}/libnative" "${ROOT_DIR}/uvc/"
cp "${WORK_DIR}/LICENSE" "${ROOT_DIR}/uvc/ANDROIDUSBCAMERA-LICENSE"
echo "Prepared AndroidUSBCamera ${VERSION} at ${UPSTREAM_COMMIT}."
