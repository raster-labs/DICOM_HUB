import {
  Component,
  EventEmitter,
  Input,
  OnChanges,
  Output,
  SimpleChanges,
  computed,
  inject,
  signal
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { AnalyticsOverview } from '../../app.models';
import { CommandCentreApiService } from '../../core/state/command-centre-api.service';

/**
 * Feature #3: Real-Time AI Model Drift, SLA Latency (P50/P95) & Clinical Agreement Analytics Dashboard.
 * Includes SVG volume/failure trends, 7d vs 30d positivity drift alerts, Radiologist Agreement matrix,
 * and JWT-authenticated CSV + pure-Java PDF Management Report export.
 */
@Component({
  selector: 'app-analytics-dashboard',
  standalone: true,
  imports: [CommonModule],
  template: `
    <div class="space-y-5 text-xs">
      <!-- Header & Controls -->
      <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm flex flex-wrap items-center justify-between gap-4">
        <div class="space-y-1">
          <div class="flex items-center gap-2.5">
            <h1 class="text-base font-extrabold text-slate-900">
              📈 AI Model Drift, SLA Latency &amp; Clinical Agreement Analytics
            </h1>
            <span class="rounded-full bg-indigo-50 border border-indigo-200 text-indigo-800 px-2.5 py-0.5 text-[10.5px] font-extrabold">
              Window: {{ range().toUpperCase() }}
            </span>
          </div>
          <p class="text-xs text-slate-500">
            Monitors rolling 7-day vs 30-day positivity &amp; confidence drift (&gt;15% or &gt;2σ), vendor P50/P95 turnaround SLA compliance, and radiologist clinical agreement.
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <!-- Range Selector -->
          <div class="inline-flex rounded-xl border border-slate-200 bg-slate-100 p-0.5">
            @for (r of ranges; track r) {
              <button
                type="button"
                (click)="setRange(r)"
                class="rounded-lg px-3 py-1.5 text-[11px] font-extrabold transition"
                [class]="range() === r ? 'bg-emerald-600 text-white shadow-sm' : 'text-slate-700 hover:bg-white'">
                {{ r.toUpperCase() }}
              </button>
            }
          </div>

          <button
            type="button"
            (click)="exportFile('csv')"
            [disabled]="exporting()"
            class="rounded-xl border border-slate-300 bg-white hover:bg-slate-50 px-3 py-2 font-bold text-slate-800">
            ⬇ Export CSV
          </button>

          <button
            type="button"
            (click)="exportFile('pdf')"
            [disabled]="exporting()"
            class="rounded-xl bg-indigo-600 hover:bg-indigo-700 text-white px-3 py-2 font-bold shadow-sm">
            📄 Export PDF Report
          </button>

          <button
            type="button"
            (click)="loadAnalytics()"
            [disabled]="loading()"
            class="rounded-xl bg-slate-900 hover:bg-slate-800 text-white px-3 py-2 font-bold">
            {{ loading() ? 'Refreshing…' : '↻ Refresh' }}
          </button>
        </div>
      </div>

      @if (overview(); as ov) {
        <!-- Summary KPI Strip -->
        <div class="grid grid-cols-2 lg:grid-cols-4 gap-3.5">
          <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
            <div class="text-[11px] font-bold text-slate-500">Studies in Window ({{ ov.range }})</div>
            <div class="mt-1 text-2xl font-extrabold text-slate-900">{{ ov.totalStudiesInRange }}</div>
            <div class="mt-0.5 text-[10.5px] text-slate-400">Site-scoped original studies</div>
          </div>

          <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
            <div class="text-[11px] font-bold text-slate-500">AI Delivery Jobs</div>
            <div class="mt-1 text-2xl font-extrabold text-indigo-700">{{ ov.totalJobsInRange }}</div>
            <div class="mt-0.5 text-[10.5px] text-slate-400">Routed across active connectors</div>
          </div>

          <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
            <div class="text-[11px] font-bold text-slate-500">AI Results Returned</div>
            <div class="mt-1 text-2xl font-extrabold text-emerald-700">{{ ov.totalResultsInRange }}</div>
            <div class="mt-0.5 text-[10.5px] text-slate-400">Re-identified draft findings</div>
          </div>

          <div
            class="rounded-2xl border p-4 shadow-sm"
            [class]="ov.driftAlertsCount > 0 ? 'border-rose-300 bg-rose-50' : 'border-emerald-200 bg-emerald-50/60'">
            <div class="text-[11px] font-bold" [class]="ov.driftAlertsCount > 0 ? 'text-rose-800' : 'text-emerald-800'">
              Active Drift Alerts
            </div>
            <div class="mt-1 text-2xl font-extrabold" [class]="ov.driftAlertsCount > 0 ? 'text-rose-700' : 'text-emerald-800'">
              {{ ov.driftAlertsCount }}
            </div>
            <div class="mt-0.5 text-[10.5px]" [class]="ov.driftAlertsCount > 0 ? 'text-rose-700' : 'text-emerald-700'">
              {{ ov.driftAlertsCount > 0 ? 'Positivity shift >15% or >2σ detected' : 'All models within statistical baseline' }}
            </div>
          </div>
        </div>

        <!-- SVG Study Volume & Job Outcome Trend Chart -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">Study Volume &amp; Job Outcome Trend</h2>
              <p class="text-[11px] text-slate-500">Bucketed throughput across {{ ov.volumeTrends.length }} intervals ({{ ov.range }})</p>
            </div>
            <div class="flex items-center gap-4 text-[11px] font-semibold">
              <span class="flex items-center gap-1.5"><span class="h-2.5 w-2.5 rounded bg-indigo-500 inline-block"></span>Studies Received</span>
              <span class="flex items-center gap-1.5"><span class="h-2.5 w-2.5 rounded bg-emerald-500 inline-block"></span>Jobs Completed</span>
              <span class="flex items-center gap-1.5"><span class="h-2.5 w-2.5 rounded bg-rose-500 inline-block"></span>Jobs Failed</span>
            </div>
          </div>

          <div class="w-full overflow-x-auto">
            <svg viewBox="0 0 760 190" class="w-full min-w-[520px] h-48">
              <!-- Horizontal grid lines -->
              @for (g of [0, 0.25, 0.5, 0.75, 1]; track g) {
                <line
                  x1="40"
                  [attr.y1]="20 + (1 - g) * 130"
                  x2="745"
                  [attr.y2]="20 + (1 - g) * 130"
                  stroke="#e2e8f0"
                  stroke-dasharray="3,3" />
                <text
                  x="34"
                  [attr.y]="24 + (1 - g) * 130"
                  text-anchor="end"
                  font-size="9"
                  fill="#64748b">
                  {{ Math.round(maxTrendValue() * g) }}
                </text>
              }

              <!-- Grouped Bars -->
              @for (pt of ov.volumeTrends; track pt.bucketLabel; let i = $index) {
                <g [attr.transform]="'translate(' + (52 + i * barGroupStep()) + ',0)'">
                  <rect
                    x="0"
                    [attr.y]="barY(pt.studiesReceived)"
                    width="14"
                    [attr.height]="barH(pt.studiesReceived)"
                    rx="3"
                    fill="#6366f1">
                    <title>{{ pt.bucketLabel }} — Studies Received: {{ pt.studiesReceived }}</title>
                  </rect>
                  <rect
                    x="17"
                    [attr.y]="barY(pt.jobsCompleted)"
                    width="14"
                    [attr.height]="barH(pt.jobsCompleted)"
                    rx="3"
                    fill="#10b981">
                    <title>{{ pt.bucketLabel }} — Jobs Completed: {{ pt.jobsCompleted }}</title>
                  </rect>
                  <rect
                    x="34"
                    [attr.y]="barY(pt.jobsFailed)"
                    width="14"
                    [attr.height]="barH(pt.jobsFailed)"
                    rx="3"
                    fill="#f43f5e">
                    <title>{{ pt.bucketLabel }} — Jobs Failed: {{ pt.jobsFailed }}</title>
                  </rect>
                  <text x="24" y="170" text-anchor="middle" font-size="9.5" fill="#475569" font-weight="600">
                    {{ pt.bucketLabel }}
                  </text>
                </g>
              }
            </svg>
          </div>
        </div>

        <!-- Model Drift Monitor Table -->
        <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
          <div>
            <h2 class="text-sm font-extrabold text-slate-900">AI Model Drift Monitor (Rolling 7d vs 30d Baseline)</h2>
            <p class="text-[11px] text-slate-500">Detects abnormal positivity shifts (&gt;15% absolute or &gt;2σ) and confidence score degradation per vendor/model.</p>
          </div>
          @if (ov.modelDriftMetrics.length === 0) {
            <div class="rounded-xl bg-slate-50 border border-slate-200 p-4 text-slate-500">
              No AI results recorded in the last 30 days yet to compute rolling drift metrics.
            </div>
          } @else {
            <div class="overflow-x-auto">
              <table class="w-full text-left border-collapse">
                <thead>
                  <tr class="border-b border-slate-200 text-[10.5px] uppercase text-slate-500">
                    <th class="py-2 pr-3">Vendor / Model</th>
                    <th class="py-2 pr-3">7d Sample</th>
                    <th class="py-2 pr-3">Baseline Sample</th>
                    <th class="py-2 pr-3">7d Positivity</th>
                    <th class="py-2 pr-3">30d Baseline</th>
                    <th class="py-2 pr-3">Delta</th>
                    <th class="py-2 pr-3">Avg Conf (7d / Base)</th>
                    <th class="py-2 pr-3">Status &amp; Diagnosis</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-slate-100">
                  @for (d of ov.modelDriftMetrics; track d.vendorId) {
                    <tr class="hover:bg-slate-50">
                      <td class="py-2.5 pr-3">
                        <div class="font-bold text-slate-900">{{ d.vendorName }}</div>
                        <div class="font-mono text-[10px] text-slate-500">{{ d.vendorCode }} · {{ d.modelName }}</div>
                      </td>
                      <td class="py-2.5 pr-3 font-mono">{{ d.recent7dCount }}</td>
                      <td class="py-2.5 pr-3 font-mono">{{ d.baseline30dCount }}</td>
                      <td class="py-2.5 pr-3 font-mono font-bold">{{ (d.recent7dPositivityRate * 100).toFixed(1) }}%</td>
                      <td class="py-2.5 pr-3 font-mono">{{ (d.baseline30dPositivityRate * 100).toFixed(1) }}%</td>
                      <td
                        class="py-2.5 pr-3 font-mono font-extrabold"
                        [class]="d.driftAlert ? 'text-rose-700' : 'text-slate-700'">
                        {{ d.positivityDelta >= 0 ? '+' : '' }}{{ (d.positivityDelta * 100).toFixed(1) }}%
                      </td>
                      <td class="py-2.5 pr-3 font-mono">
                        {{ (d.recent7dAvgConfidence * 100).toFixed(0) }}% / {{ (d.baseline30dAvgConfidence * 100).toFixed(0) }}%
                      </td>
                      <td class="py-2.5 pr-3">
                        <span
                          class="rounded-full px-2 py-0.5 text-[10px] font-extrabold mr-2"
                          [class]="d.driftAlert ? 'bg-rose-100 text-rose-800 border border-rose-300' : 'bg-emerald-100 text-emerald-800 border border-emerald-300'">
                          {{ d.driftAlert ? 'DRIFT ALERT' : 'STABLE' }}
                        </span>
                        <span class="text-[11px] text-slate-600">{{ d.driftReason }}</span>
                      </td>
                    </tr>
                  }
                </tbody>
              </table>
            </div>
          }
        </div>

        <!-- Bottom Two-Column Grid: Vendor SLA Latency + Clinical Agreement -->
        <div class="grid grid-cols-1 xl:grid-cols-2 gap-4">
          <!-- Vendor Turnaround Latency & SLA Compliance -->
          <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">Vendor Turnaround Latency (P50 / P95) &amp; SLA</h2>
              <p class="text-[11px] text-slate-500">End-to-end delivery-to-result latency compared against configured vendor SLA targets.</p>
            </div>
            @if (ov.vendorSlaMetrics.length === 0) {
              <div class="rounded-xl bg-slate-50 border border-slate-200 p-4 text-slate-500">No vendors configured for this site.</div>
            } @else {
              <div class="overflow-x-auto">
                <table class="w-full text-left border-collapse">
                  <thead>
                    <tr class="border-b border-slate-200 text-[10.5px] uppercase text-slate-500">
                      <th class="py-2 pr-2">Vendor</th>
                      <th class="py-2 pr-2">Jobs</th>
                      <th class="py-2 pr-2">P50 / P95</th>
                      <th class="py-2 pr-2">SLA Target</th>
                      <th class="py-2">SLA Adherence</th>
                    </tr>
                  </thead>
                  <tbody class="divide-y divide-slate-100">
                    @for (s of ov.vendorSlaMetrics; track s.vendorId) {
                      <tr class="hover:bg-slate-50">
                        <td class="py-2 pr-2">
                          <div class="font-bold text-slate-900">{{ s.vendorName }}</div>
                          <div class="font-mono text-[10px] text-slate-500">{{ s.vendorCode }}</div>
                        </td>
                        <td class="py-2 pr-2 font-mono">
                          {{ s.completedJobs }}/{{ s.totalJobs }}
                          @if (s.failedJobs > 0) {
                            <span class="text-rose-600 font-bold">({{ s.failedJobs }} fail)</span>
                          }
                        </td>
                        <td class="py-2 pr-2 font-mono">{{ s.p50Seconds }}s / {{ s.p95Seconds }}s</td>
                        <td class="py-2 pr-2 font-mono">{{ s.slaMinutes }}m</td>
                        <td class="py-2">
                          <div class="flex items-center gap-2">
                            <div class="flex-1 h-2 rounded-full bg-slate-200 overflow-hidden min-w-[60px]">
                              <div
                                class="h-full rounded-full"
                                [style.width.%]="Math.min(100, Math.max(0, s.slaCompliancePercent))"
                                [class]="s.slaCompliancePercent >= 90 ? 'bg-emerald-500' : (s.slaCompliancePercent >= 75 ? 'bg-amber-500' : 'bg-rose-500')"></div>
                            </div>
                            <span class="font-mono font-bold w-11 text-right">{{ s.slaCompliancePercent }}%</span>
                          </div>
                        </td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            }
          </div>

          <!-- Radiologist Clinical Agreement Matrix -->
          <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-3">
            <div>
              <h2 class="text-sm font-extrabold text-slate-900">Radiologist Clinical Agreement Matrix</h2>
              <p class="text-[11px] text-slate-500">Breakdown of clinician dispositions (Accepted, Edited, Rejected, Pending Review) per AI vendor.</p>
            </div>
            @if (ov.clinicalAgreementMatrix.length === 0) {
              <div class="rounded-xl bg-slate-50 border border-slate-200 p-4 text-slate-500">
                No radiologist disposition outcomes recorded within {{ ov.range }} yet.
              </div>
            } @else {
              <div class="overflow-x-auto">
                <table class="w-full text-left border-collapse">
                  <thead>
                    <tr class="border-b border-slate-200 text-[10.5px] uppercase text-slate-500">
                      <th class="py-2 pr-2">Vendor</th>
                      <th class="py-2 pr-2 text-emerald-700">Accepted</th>
                      <th class="py-2 pr-2 text-amber-700">Edited</th>
                      <th class="py-2 pr-2 text-rose-700">Rejected</th>
                      <th class="py-2 pr-2 text-slate-500">Pending</th>
                      <th class="py-2 text-right">Agreement %</th>
                    </tr>
                  </thead>
                  <tbody class="divide-y divide-slate-100">
                    @for (a of ov.clinicalAgreementMatrix; track a.vendorId) {
                      <tr class="hover:bg-slate-50">
                        <td class="py-2 pr-2">
                          <div class="font-bold text-slate-900">{{ a.vendorName }}</div>
                          <div class="font-mono text-[10px] text-slate-500">{{ a.vendorCode }}</div>
                        </td>
                        <td class="py-2 pr-2 font-mono font-bold text-emerald-700">{{ a.acceptedCount }}</td>
                        <td class="py-2 pr-2 font-mono font-bold text-amber-700">{{ a.editedCount }}</td>
                        <td class="py-2 pr-2 font-mono font-bold text-rose-700">{{ a.rejectedCount }}</td>
                        <td class="py-2 pr-2 font-mono text-slate-500">{{ a.pendingReviewCount }}</td>
                        <td class="py-2 text-right">
                          <span class="rounded-full bg-indigo-50 border border-indigo-200 text-indigo-900 px-2.5 py-0.5 font-mono font-extrabold">
                            {{ a.agreementRatePercent }}%
                          </span>
                        </td>
                      </tr>
                    }
                  </tbody>
                </table>
              </div>
            }
          </div>
        </div>
      } @else {
        <div class="rounded-2xl border border-slate-200 bg-white p-10 text-center text-slate-500">
          Loading AI Drift, SLA &amp; Clinical Agreement analytics…
        </div>
      }
    </div>
  `
})
export class AnalyticsDashboardComponent implements OnChanges {
  private readonly api = inject(CommandCentreApiService);
  protected readonly Math = Math;

  @Input({ required: true }) siteId = '';
  @Output() toast = new EventEmitter<{
    type: 'success' | 'error' | 'warning' | 'info';
    title: string;
    message: string;
  }>();

  readonly ranges: Array<'24h' | '7d' | '30d'> = ['24h', '7d', '30d'];
  readonly range = signal<'24h' | '7d' | '30d'>('30d');
  readonly overview = signal<AnalyticsOverview | null>(null);
  readonly loading = signal<boolean>(false);
  readonly exporting = signal<boolean>(false);

  readonly maxTrendValue = computed(() => {
    const ov = this.overview();
    if (!ov || !ov.volumeTrends.length) return 4;
    let max = 4;
    for (const p of ov.volumeTrends) {
      max = Math.max(max, p.studiesReceived, p.jobsCompleted, p.jobsFailed);
    }
    return max;
  });

  readonly barGroupStep = computed(() => {
    const count = this.overview()?.volumeTrends.length || 1;
    return Math.max(54, Math.floor(690 / count));
  });

  barH(value: number): number {
    const max = this.maxTrendValue();
    return Math.max(value > 0 ? 4 : 1, Math.round((value / max) * 130));
  }

  barY(value: number): number {
    return 150 - this.barH(value);
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['siteId'] && this.siteId) {
      this.loadAnalytics();
    }
  }

  setRange(r: '24h' | '7d' | '30d'): void {
    this.range.set(r);
    this.loadAnalytics();
  }

  loadAnalytics(): void {
    if (!this.siteId) return;
    this.loading.set(true);
    this.api.getAnalyticsOverview(this.siteId, this.range()).subscribe({
      next: (data) => {
        this.overview.set(data);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Analytics Load Failed',
          message: err?.error?.message || err?.message || 'Unable to compute analytics metrics.'
        });
      }
    });
  }

  exportFile(format: 'csv' | 'pdf'): void {
    if (!this.siteId) return;
    this.exporting.set(true);
    this.api.exportAnalyticsReport(this.siteId, this.range(), format).subscribe({
      next: (resp) => {
        this.exporting.set(false);
        if (resp.body) {
          this.api.triggerBlobDownload(
            resp.body,
            `dicomhub-analytics-${this.range()}.${format}`,
            resp.headers.get('Content-Disposition')
          );
          this.toast.emit({
            type: 'success',
            title: `Analytics ${format.toUpperCase()} Exported`,
            message: `Downloaded ${format.toUpperCase()} management report for window ${this.range()}.`
          });
        }
      },
      error: (err) => {
        this.exporting.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Report Export Failed',
          message: err?.error?.message || err?.message || 'Unable to export report.'
        });
      }
    });
  }
}
