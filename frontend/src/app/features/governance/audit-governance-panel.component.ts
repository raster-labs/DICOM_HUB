import {
  Component,
  EventEmitter,
  Input,
  OnChanges,
  Output,
  SimpleChanges,
  inject,
  signal
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import {
  DiskQuotaStatus,
  DpdpErasureRequest,
  HashChainVerification,
  StorageCommitmentRecord
} from '../../app.models';
import { CommandCentreApiService } from '../../core/state/command-centre-api.service';

/**
 * Features #15 & #12: Governance & Compliance Control Bar inside Audit Trail & Alerts:
 * - Tamper-Evident SHA-256 Audit Hash Chain Verification + Signed CSV/JSON Bundle Export
 * - Storage Disk Quota Guardrails & Working-Copy-Only Emergency Purge
 * - India DPDP Act 2023 Right-to-Erasure Workflow (honoring Legal Hold)
 * - DICOM Storage Commitment (N-ACTION / N-EVENT-REPORT) Ledger
 */
@Component({
  selector: 'app-audit-governance-panel',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="space-y-4 text-xs">
      <!-- Row 1: Audit Hash Chain Integrity & Disk Quota Guardrails -->
      <div class="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <!-- Tamper-Evident Audit Hash Chain Card -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">
                ⛨ Tamper-Evident SHA-256 Audit Hash Chain (DPDP / NABH)
              </h2>
              <p class="text-[11px] text-slate-500">
                Cryptographically verifies every site-scoped audit event hash linkage and exports SHA-256 signed bundles.
              </p>
            </div>
            <button
              type="button"
              (click)="verifyHashChain()"
              [disabled]="verifying()"
              class="rounded-xl bg-emerald-600 hover:bg-emerald-700 disabled:opacity-50 text-white px-3.5 py-2 font-extrabold shadow-sm">
              {{ verifying() ? 'Verifying…' : '⛨ Verify Hash Chain' }}
            </button>
          </div>

          @if (chainVerification(); as cv) {
            <div
              class="rounded-xl border p-3 space-y-1"
              [class]="cv.valid ? 'border-emerald-300 bg-emerald-50 text-emerald-950' : 'border-rose-300 bg-rose-50 text-rose-950'">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <span class="font-extrabold">
                  {{ cv.valid ? '✓ CHAIN VERIFIED INTACT' : '✕ TAMPER DETECTED IN AUDIT CHAIN' }}
                </span>
                <span class="font-mono text-[10.5px] font-bold">
                  Checked: {{ cv.checkedCount }} event(s)
                  @if (cv.legacyUnhashedCount > 0) {
                    · Legacy: {{ cv.legacyUnhashedCount }}
                  }
                </span>
              </div>
              <div class="text-[11px]">{{ cv.message }}</div>
              <div class="font-mono text-[10px] opacity-80 truncate">
                Latest Digest: {{ cv.lastVerifiedHash }}
              </div>
            </div>
          }

          <div class="flex flex-wrap items-center justify-between gap-2 pt-1">
            <div class="flex flex-wrap items-center gap-2">
              <button
                type="button"
                (click)="exportAudit('csv')"
                [disabled]="exportingAudit()"
                class="rounded-xl border border-slate-300 bg-white hover:bg-slate-50 px-3 py-1.5 font-bold text-slate-800">
                ⬇ Export Signed CSV
              </button>
              <button
                type="button"
                (click)="exportAudit('json')"
                [disabled]="exportingAudit()"
                class="rounded-xl border border-indigo-300 bg-indigo-50 hover:bg-indigo-100 px-3 py-1.5 font-bold text-indigo-900">
                ⬇ Export Signed JSON
              </button>
            </div>
            @if (lastBundleSha256()) {
              <span class="font-mono text-[10px] text-slate-500">
                Bundle SHA-256: <strong class="text-slate-800">{{ lastBundleSha256().substring(0, 16) }}…</strong>
              </span>
            }
          </div>
        </div>

        <!-- Storage Disk Quota Guardrail Card -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">
                💾 Storage Disk Quota Guardrail
              </h2>
              <p class="text-[11px] text-slate-500">
                Monitors local repository capacity; emergency purge removes ONLY completed vendor working copies.
              </p>
            </div>
            <div class="flex items-center gap-2">
              <button
                type="button"
                (click)="loadDiskQuota()"
                class="rounded-xl border border-slate-300 bg-white hover:bg-slate-50 px-2.5 py-1.5 font-bold text-slate-700">
                ↻ Check
              </button>
              <button
                type="button"
                (click)="runEmergencyCleanup()"
                [disabled]="cleaning()"
                class="rounded-xl bg-amber-500 hover:bg-amber-600 disabled:opacity-50 text-slate-950 px-3 py-1.5 font-extrabold shadow-sm">
                {{ cleaning() ? 'Purging…' : '🧹 Emergency Working-Copy Purge' }}
              </button>
            </div>
          </div>

          @if (diskQuota(); as dq) {
            <div class="space-y-2">
              <div class="flex items-center justify-between text-[11px]">
                <span class="font-mono text-slate-600 truncate max-w-xs" [title]="dq.storageRoot">{{ dq.storageRoot }}</span>
                <span
                  class="rounded-full px-2.5 py-0.5 text-[10px] font-extrabold"
                  [class]="dq.healthStatus === 'HEALTHY'
                    ? 'bg-emerald-100 text-emerald-800 border border-emerald-300'
                    : (dq.healthStatus === 'WARNING'
                      ? 'bg-amber-100 text-amber-900 border border-amber-300'
                      : 'bg-rose-100 text-rose-900 border border-rose-300')">
                  {{ dq.healthStatus }} · {{ dq.usedPercent }}% Used
                </span>
              </div>

              <div class="h-2.5 w-full rounded-full bg-slate-200 overflow-hidden">
                <div
                  class="h-full rounded-full transition-all"
                  [style.width.%]="Math.min(100, Math.max(0, dq.usedPercent))"
                  [class]="dq.usedPercent >= dq.criticalThresholdPercent
                    ? 'bg-rose-600'
                    : (dq.usedPercent >= dq.warnThresholdPercent ? 'bg-amber-500' : 'bg-emerald-500')"></div>
              </div>

              <div class="flex flex-wrap items-center justify-between gap-2 text-[10.5px] text-slate-600">
                <span>Usable: <strong>{{ formatGb(dq.usableBytes) }}</strong> / Total: <strong>{{ formatGb(dq.totalBytes) }}</strong></span>
                <span>Warn: <strong>{{ dq.warnThresholdPercent }}%</strong> · Critical: <strong>{{ dq.criticalThresholdPercent }}%</strong> · Original Repo Protected</span>
              </div>
            </div>
          } @else {
            <div class="text-slate-400">Checking storage quota…</div>
          }
        </div>
      </div>

      <!-- Row 2: DPDP Act 2023 Right-to-Erasure & DICOM Storage Commitment Ledger -->
      <div class="grid grid-cols-1 xl:grid-cols-2 gap-4">
        <!-- DPDP Act 2023 Right-to-Erasure Panel -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div>
            <h2 class="text-sm font-extrabold text-slate-900">
              🇮🇳 India DPDP Act 2023 – Right-to-Erasure Governance
            </h2>
            <p class="text-[11px] text-slate-500">
              Erases site-scoped studies, DICOM files, AI outputs, and AES-256 pseudonym mappings for a patient while preserving a zero-PHI hash-chained audit record.
              <strong class="text-amber-800">Studies under active Legal Hold are automatically protected.</strong>
            </p>
          </div>

          <div class="rounded-xl border border-rose-200 bg-rose-50/40 p-3 grid grid-cols-1 sm:grid-cols-3 gap-2.5 items-end">
            <div>
              <label class="block text-[10px] font-bold text-slate-700 mb-1">Patient ID or SHA-256 Hash</label>
              <input
                type="text"
                [(ngModel)]="erasureForm.patientIdOrHash"
                placeholder="e.g. PAT-9001 or 64-char hash"
                class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono text-[11px]" />
            </div>
            <div>
              <label class="block text-[10px] font-bold text-slate-700 mb-1">Ticket / Request Reference</label>
              <input
                type="text"
                [(ngModel)]="erasureForm.requestReference"
                placeholder="e.g. DPDP-2026-0042"
                class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono text-[11px]" />
            </div>
            <button
              type="button"
              (click)="submitDpdpErasure()"
              [disabled]="!erasureForm.patientIdOrHash.trim() || executingErasure()"
              class="rounded-xl bg-rose-600 hover:bg-rose-700 disabled:opacity-50 text-white py-2 px-3 font-extrabold">
              {{ executingErasure() ? 'Executing…' : 'Execute Erasure Request' }}
            </button>
            <div class="sm:col-span-3">
              <input
                type="text"
                [(ngModel)]="erasureForm.reason"
                placeholder="Reason / DPO Approval Note (optional)"
                class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-[11px]" />
            </div>
          </div>

          @if (erasureHistory().length > 0) {
            <div class="overflow-x-auto max-h-48">
              <table class="w-full text-left border-collapse">
                <thead>
                  <tr class="border-b border-slate-200 text-[10px] uppercase text-slate-500">
                    <th class="py-1.5 pr-2">Ref</th>
                    <th class="py-1.5 pr-2">Status</th>
                    <th class="py-1.5 pr-2">Erased (Studies/Files/Vault)</th>
                    <th class="py-1.5">By</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-slate-100 text-[11px]">
                  @for (req of erasureHistory(); track req.id) {
                    <tr>
                      <td class="py-1.5 pr-2 font-mono font-bold">{{ req.requestReference }}</td>
                      <td class="py-1.5 pr-2">
                        <span
                          class="rounded-full px-2 py-0.5 text-[10px] font-bold"
                          [class]="req.status === 'COMPLETED'
                            ? 'bg-emerald-100 text-emerald-800'
                            : (req.status.includes('LEGAL_HOLD') ? 'bg-amber-100 text-amber-900' : 'bg-slate-100 text-slate-700')">
                          {{ req.status }}
                        </span>
                      </td>
                      <td class="py-1.5 pr-2 font-mono">{{ req.studiesErased }} / {{ req.filesErased }} / {{ req.pseudonymsErased }}</td>
                      <td class="py-1.5 text-slate-600">{{ req.executedBy || req.requestedBy }}</td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          } @else {
            <div class="text-[11px] text-slate-400">No DPDP Right-to-Erasure requests executed for this site yet.</div>
          }
        </div>

        <!-- DICOM Storage Commitment (N-ACTION / N-EVENT-REPORT) Ledger -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div class="flex items-center justify-between gap-2">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">
                🔒 DICOM Storage Commitment Ledger (SOP 1.2.840.10008.1.20.1)
              </h2>
              <p class="text-[11px] text-slate-500">
                Audits scanner/PACS N-ACTION safekeeping commitments verified against SHA-256 original-repo checksums.
              </p>
            </div>
            <button
              type="button"
              (click)="loadStorageCommitments()"
              class="rounded-xl border border-slate-300 bg-white hover:bg-slate-50 px-2.5 py-1.5 font-bold text-slate-700">
              ↻ Refresh
            </button>
          </div>

          @if (commitments().length > 0) {
            <div class="overflow-x-auto max-h-60">
              <table class="w-full text-left border-collapse">
                <thead>
                  <tr class="border-b border-slate-200 text-[10px] uppercase text-slate-500">
                    <th class="py-1.5 pr-2">Calling AE</th>
                    <th class="py-1.5 pr-2">Transaction UID</th>
                    <th class="py-1.5 pr-2">Committed / Req</th>
                    <th class="py-1.5">Status</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-slate-100 text-[11px]">
                  @for (c of commitments(); track c.id) {
                    <tr>
                      <td class="py-1.5 pr-2 font-mono font-bold text-slate-800">{{ c.callingAeTitle }}</td>
                      <td class="py-1.5 pr-2 font-mono text-[10px] text-slate-600 truncate max-w-[160px]" [title]="c.transactionUid">{{ c.transactionUid }}</td>
                      <td class="py-1.5 pr-2 font-mono">{{ c.committedCount }}/{{ c.requestedCount }}</td>
                      <td class="py-1.5">
                        <span
                          class="rounded-full px-2 py-0.5 text-[10px] font-bold"
                          [class]="c.status === 'COMMITTED' ? 'bg-emerald-100 text-emerald-800' : 'bg-amber-100 text-amber-900'">
                          {{ c.status }}
                        </span>
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          } @else {
            <div class="rounded-xl bg-slate-50 border border-slate-200 p-4 text-[11px] text-slate-500">
              Storage Commitment Push Model SCP is active on the DICOM listener. No N-ACTION commitment transactions have been requested yet.
            </div>
          }
        </div>
      </div>
    </div>
  `
})
export class AuditGovernancePanelComponent implements OnChanges {
  private readonly api = inject(CommandCentreApiService);
  protected readonly Math = Math;

  @Input({ required: true }) siteId = '';
  @Output() dataChanged = new EventEmitter<void>();
  @Output() toast = new EventEmitter<{
    type: 'success' | 'error' | 'warning' | 'info';
    title: string;
    message: string;
  }>();

  readonly chainVerification = signal<HashChainVerification | null>(null);
  readonly verifying = signal<boolean>(false);
  readonly exportingAudit = signal<boolean>(false);
  readonly lastBundleSha256 = signal<string>('');
  readonly diskQuota = signal<DiskQuotaStatus | null>(null);
  readonly cleaning = signal<boolean>(false);
  readonly erasureHistory = signal<DpdpErasureRequest[]>([]);
  readonly executingErasure = signal<boolean>(false);
  readonly commitments = signal<StorageCommitmentRecord[]>([]);

  erasureForm = {
    patientIdOrHash: '',
    requestReference: '',
    reason: ''
  };

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['siteId'] && this.siteId) {
      this.loadAll();
    }
  }

  loadAll(): void {
    this.loadDiskQuota();
    this.loadDpdpHistory();
    this.loadStorageCommitments();
  }

  verifyHashChain(): void {
    if (!this.siteId) return;
    this.verifying.set(true);
    this.api.verifyAuditChain(this.siteId).subscribe({
      next: (res) => {
        this.chainVerification.set(res);
        this.verifying.set(false);
        this.toast.emit({
          type: res.valid ? 'success' : 'error',
          title: res.valid ? 'Audit Hash Chain Verified' : 'Audit Tamper Alert!',
          message: res.message
        });
      },
      error: (err) => {
        this.verifying.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Verification Failed',
          message: err?.error?.message || err?.message || 'Unable to verify audit hash chain.'
        });
      }
    });
  }

  exportAudit(format: 'csv' | 'json'): void {
    if (!this.siteId) return;
    this.exportingAudit.set(true);
    this.api.exportSignedAuditBundle(this.siteId, format).subscribe({
      next: (resp) => {
        this.exportingAudit.set(false);
        const sha = resp.headers.get('X-Audit-Bundle-SHA256') || '';
        this.lastBundleSha256.set(sha);
        if (resp.body) {
          this.api.triggerBlobDownload(
            resp.body,
            `dicomhub-audit-chain.${format}`,
            resp.headers.get('Content-Disposition')
          );
          this.toast.emit({
            type: 'success',
            title: `Signed Audit ${format.toUpperCase()} Exported`,
            message: sha ? `SHA-256 Digest: ${sha.substring(0, 20)}…` : 'Audit bundle downloaded.'
          });
        }
      },
      error: (err) => {
        this.exportingAudit.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Audit Export Failed',
          message: err?.error?.message || err?.message || 'Unable to export signed audit bundle.'
        });
      }
    });
  }

  loadDiskQuota(): void {
    if (!this.siteId) return;
    this.api.getDiskQuota(this.siteId).subscribe({
      next: (dq) => this.diskQuota.set(dq),
      error: () => {}
    });
  }

  runEmergencyCleanup(): void {
    if (!this.siteId) return;
    this.cleaning.set(true);
    this.api.triggerEmergencyWorkingCopyCleanup(this.siteId).subscribe({
      next: (res) => {
        this.cleaning.set(false);
        this.toast.emit({
          type: 'success',
          title: 'Working-Copy Emergency Purge Done',
          message: `Cleaned ${res.cleanedWorkingCopies} completed working copy folder(s). Original DICOM Repository untouched.`
        });
        this.loadDiskQuota();
        this.dataChanged.emit();
      },
      error: (err) => {
        this.cleaning.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Emergency Cleanup Failed',
          message: err?.error?.message || err?.message || 'Unable to purge working copies.'
        });
      }
    });
  }

  loadDpdpHistory(): void {
    if (!this.siteId) return;
    this.api.listDpdpErasureRequests(this.siteId).subscribe({
      next: (rows) => this.erasureHistory.set(rows),
      error: () => {}
    });
  }

  submitDpdpErasure(): void {
    if (!this.siteId || !this.erasureForm.patientIdOrHash.trim()) return;
    this.executingErasure.set(true);
    this.api
      .executeDpdpErasure(this.siteId, {
        patientIdOrHash: this.erasureForm.patientIdOrHash.trim(),
        requestReference: this.erasureForm.requestReference.trim() || `DPDP-${Date.now()}`,
        reason: this.erasureForm.reason.trim() || 'DPDP Act 2023 Right-to-Erasure request'
      })
      .subscribe({
        next: (res) => {
          this.executingErasure.set(false);
          this.erasureForm = { patientIdOrHash: '', requestReference: '', reason: '' };
          this.toast.emit({
            type: res.status === 'BLOCKED_LEGAL_HOLD' ? 'warning' : 'success',
            title: `DPDP Erasure: ${res.status}`,
            message: `Ref ${res.requestReference}: erased ${res.studiesErased} study(ies), ${res.filesErased} file(s), ${res.pseudonymsErased} vault entry(ies).`
          });
          this.loadDpdpHistory();
          this.dataChanged.emit();
        },
        error: (err) => {
          this.executingErasure.set(false);
          this.toast.emit({
            type: 'error',
            title: 'DPDP Erasure Failed',
            message: err?.error?.message || err?.message || 'Requires User Management / DPO authorization.'
          });
        }
      });
  }

  loadStorageCommitments(): void {
    if (!this.siteId) return;
    this.api.listStorageCommitments(this.siteId).subscribe({
      next: (rows) => this.commitments.set(rows),
      error: () => {}
    });
  }

  formatGb(bytes: number): string {
    if (!bytes || bytes <= 0) return '0 GB';
    return (bytes / (1024 * 1024 * 1024)).toFixed(1) + ' GB';
  }
}
