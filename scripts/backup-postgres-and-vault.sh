#!/usr/bin/env bash
# =============================================================================
# DICOM Hub – Encrypted PostgreSQL + Pseudonym Vault + Storage Manifest Backup
# Feature #15: On-premise hospital DR backup hook (India DPDP Act 2023 compliant)
#
# Usage:
#   BACKUP_PASSPHRASE="..." ./scripts/backup-postgres-and-vault.sh /var/backups/dicomhub
#   ./scripts/backup-postgres-and-vault.sh /var/backups/dicomhub --restore <archive.tar.gz.enc>
# =============================================================================
set -euo pipefail

BACKUP_ROOT="${1:-./backups}"
MODE="${2:---backup}"
RESTORE_ARCHIVE="${3:-}"

PG_HOST="${POSTGRES_HOST:-127.0.0.1}"
PG_PORT="${POSTGRES_PORT:-5432}"
PG_DB="${POSTGRES_DB:-dicomhub}"
PG_USER="${POSTGRES_USER:-dicomhub}"
STORAGE_ROOT="${HUB_STORAGE_ROOT:-./storage}"
PASSPHRASE="${BACKUP_PASSPHRASE:-}"

if [[ -z "${PASSPHRASE}" ]]; then
  echo "ERROR: Set BACKUP_PASSPHRASE environment variable to encrypt/decrypt backup archives (AES-256-CBC + PBKDF2)." >&2
  exit 1
fi

if [[ "${MODE}" == "--restore" ]]; then
  if [[ -z "${RESTORE_ARCHIVE}" || ! -f "${RESTORE_ARCHIVE}" ]]; then
    echo "ERROR: Provide path to encrypted backup archive: --restore <file.tar.gz.enc>" >&2
    exit 1
  fi
  WORK_DIR="$(mktemp -d)"
  trap 'rm -rf "${WORK_DIR}"' EXIT
  echo "[1/3] Decrypting archive ${RESTORE_ARCHIVE}..."
  openssl enc -d -aes-256-cbc -pbkdf2 -iter 100000 -pass env:BACKUP_PASSPHRASE \
    -in "${RESTORE_ARCHIVE}" | tar -xz -C "${WORK_DIR}"
  echo "[2/3] Verifying SHA-256 manifest..."
  (cd "${WORK_DIR}" && shasum -a 256 -c manifest.sha256)
  echo "[3/3] Restoring PostgreSQL database ${PG_DB} on ${PG_HOST}:${PG_PORT}..."
  pg_restore --clean --if-exists -h "${PG_HOST}" -p "${PG_PORT}" -U "${PG_USER}" -d "${PG_DB}" "${WORK_DIR}/dicomhub.pgdump"
  echo "Restore completed successfully."
  exit 0
fi

STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "${WORK_DIR}"' EXIT
mkdir -p "${BACKUP_ROOT}"

echo "[1/4] Dumping PostgreSQL database (${PG_DB} including encrypted pseudonym_mappings & audit_events)..."
pg_dump -Fc -h "${PG_HOST}" -p "${PG_PORT}" -U "${PG_USER}" -d "${PG_DB}" -f "${WORK_DIR}/dicomhub.pgdump"

echo "[2/4] Generating SHA-256 provenance manifest for Original DICOM Repository..."
if [[ -d "${STORAGE_ROOT}/original-repo" ]]; then
  find "${STORAGE_ROOT}/original-repo" -type f -name '*.dcm' -exec shasum -a 256 {} + > "${WORK_DIR}/original-repo.sha256" || true
else
  touch "${WORK_DIR}/original-repo.sha256"
fi

echo "[3/4] Writing bundle integrity checksums..."
(cd "${WORK_DIR}" && shasum -a 256 dicomhub.pgdump original-repo.sha256 > manifest.sha256)

OUT_FILE="${BACKUP_ROOT}/dicomhub-backup-${STAMP}.tar.gz.enc"
echo "[4/4] Packaging & encrypting archive -> ${OUT_FILE}..."
tar -cz -C "${WORK_DIR}" dicomhub.pgdump original-repo.sha256 manifest.sha256 \
  | openssl enc -aes-256-cbc -salt -pbkdf2 -iter 100000 -pass env:BACKUP_PASSPHRASE -out "${OUT_FILE}"

shasum -a 256 "${OUT_FILE}" > "${OUT_FILE}.sha256"
echo "Backup complete: ${OUT_FILE} (SHA-256 written to ${OUT_FILE}.sha256)"
