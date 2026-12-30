import {
  Component,
  EventEmitter,
  Input,
  OnChanges,
  OnDestroy,
  Output,
  SimpleChanges,
  inject,
  signal
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { HttpClient } from '@angular/common/http';
import { StatTriageItem } from '../../app.models';

/**
 * Feature #14: Persistent Top-of-Workspace STAT / URGENT Clinical Triage Banner.
 * Displays active unacknowledged critical AI findings with live 1-second SLA countdowns,
 * direct jump into the Multi-Slice DICOM Viewer, and audited radiologist acknowledgement.
 */
@Component({
  selector: 'app-stat-triage-banner',
  standalone: true,
  imports: [CommonModule],
  template: `
    @if (items().length > 0) {
      <div class="bg-gradient-to-r from-rose-700 via-rose-600 to-amber-600 text-white border-b-2 border-rose-900 shadow-lg px-4 py-2.5">
        <div class="max-w-[1600px] mx-auto space-y-2">
          <div class="flex flex-wrap items-center justify-between gap-2 text-xs">
            <div class="flex items-center gap-2 font-extrabold">
              <span class="inline-flex h-2.5 w-2.5 rounded-full bg-white animate-ping"></span>
              <span>🚨 CRITICAL AI TRIAGE QUEUE ({{ items().length }} Unacknowledged)</span>
              <span class="rounded-full bg-black/25 px-2 py-0.5 text-[10px] font-bold">
                AI-generated – not verified · Clinical Review Required
              </span>
            </div>
            <button
              type="button"
              (click)="refresh()"
              class="rounded-lg bg-white/15 hover:bg-white/25 px-2.5 py-0.5 text-[11px] font-bold">
              ↻ Refresh Queue
            </button>
          </div>

          <div class="space-y-1.5">
            @for (it of items(); track it.resultId) {
              <div class="rounded-xl bg-slate-950/35 border border-white/20 px-3 py-2 flex flex-wrap items-center justify-between gap-2.5 text-xs">
                <div class="flex flex-wrap items-center gap-2 min-w-0">
                  <span
                    class="rounded-md px-2 py-0.5 text-[10.5px] font-extrabold shrink-0"
                    [class]="it.urgencyLevel === 'STAT' ? 'bg-white text-rose-800' : 'bg-amber-300 text-slate-950'">
                    {{ it.urgencyLevel }}
                  </span>
                  <span class="font-extrabold whitespace-nowrap">{{ it.patientName }} ({{ it.patientId }})</span>
                  <span class="rounded bg-white/15 px-1.5 py-0.5 font-mono text-[10.5px] font-bold">
                    {{ it.modality }}
                  </span>
                  <span class="text-rose-100 truncate max-w-[440px]" [title]="it.criticalFindingSummary">
                    {{ it.criticalFindingSummary || it.studyDescription }}
                  </span>
                </div>

                <div class="flex flex-wrap items-center gap-2 shrink-0">
                  <span
                    class="rounded-lg px-2 py-1 font-mono text-[11px] font-extrabold"
                    [class]="computeRemainingSeconds(it) < 0 ? 'bg-black text-rose-300 border border-rose-400' : 'bg-white/15 text-white'">
                    ⏱ {{ formatCountdown(computeRemainingSeconds(it)) }}
                  </span>
                  <button
                    type="button"
                    (click)="openViewer.emit(it.studyId)"
                    class="rounded-lg bg-white text-slate-900 hover:bg-slate-100 px-2.5 py-1 text-[11px] font-extrabold shadow-xs">
                    🩻 Open Viewer
                  </button>
                  <button
                    type="button"
                    (click)="acknowledge(it)"
                    [disabled]="acknowledgingId() === it.resultId"
                    class="rounded-lg bg-emerald-500 hover:bg-emerald-400 disabled:opacity-50 text-slate-950 px-2.5 py-1 text-[11px] font-extrabold shadow-xs">
                    {{ acknowledgingId() === it.resultId ? 'Saving...' : '✓ Acknowledge' }}
                  </button>
                </div>
              </div>
            }
          </div>
        </div>
      </div>
    }
  `
})
export class StatTriageBannerComponent implements OnChanges, OnDestroy {
  private readonly http = inject(HttpClient);

  @Input({ required: true }) siteId!: string;
  @Input() refreshSignal = 0;
  @Output() openViewer = new EventEmitter<string>();
  @Output() acknowledged = new EventEmitter<StatTriageItem>();

  readonly items = signal<StatTriageItem[]>([]);
  readonly acknowledgingId = signal<string | null>(null);
  readonly nowEpochMs = signal<number>(Date.now());
  private ticker: any = null;

  constructor() {
    this.ticker = setInterval(() => {
      if (this.items().length > 0) {
        this.nowEpochMs.set(Date.now());
      }
    }, 1000);
  }

  ngOnChanges(changes: SimpleChanges): void {
    if ((changes['siteId'] || changes['refreshSignal']) && this.siteId) {
      this.refresh();
    }
  }

  ngOnDestroy(): void {
    if (this.ticker) {
      clearInterval(this.ticker);
      this.ticker = null;
    }
  }

  refresh(): void {
    if (!this.siteId) return;
    this.http.get<StatTriageItem[]>(`/api/v1/triage/stat-queue?siteId=${this.siteId}`).subscribe({
      next: (list) => this.items.set(list || []),
      error: () => {}
    });
  }

  acknowledge(item: StatTriageItem): void {
    if (this.acknowledgingId()) return;
    this.acknowledgingId.set(item.resultId);
    this.http
      .post<StatTriageItem>(`/api/v1/results/${item.resultId}/acknowledge-stat?siteId=${this.siteId}`, {
        note: 'Acknowledged in Command Centre STAT Triage Banner'
      })
      .subscribe({
        next: (updated) => {
          this.acknowledgingId.set(null);
          this.items.update((list) => list.filter((x) => x.resultId !== item.resultId));
          this.acknowledged.emit(updated);
        },
        error: () => {
          this.acknowledgingId.set(null);
        }
      });
  }

  computeRemainingSeconds(item: StatTriageItem): number {
    if (!item.slaDeadlineAt) return item.remainingSeconds || 0;
    const deadlineMs = Date.parse(item.slaDeadlineAt);
    if (Number.isNaN(deadlineMs)) return item.remainingSeconds || 0;
    return Math.floor((deadlineMs - this.nowEpochMs()) / 1000);
  }

  formatCountdown(sec: number): string {
    if (sec < 0) {
      const over = Math.abs(sec);
      const m = Math.floor(over / 60);
      const s = over % 60;
      return `SLA BREACHED +${m}m ${String(s).padStart(2, '0')}s`;
    }
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return `SLA ${m}m ${String(s).padStart(2, '0')}s`;
  }
}
