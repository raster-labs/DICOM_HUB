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
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import {
  StudyRecord,
  ValidationDatasetView,
  ValidationRunView,
  VendorConfig,
  VendorMetricRow
} from '../../app.models';

/**
 * Feature #1: Privacy-Preserving Clinical Model Validation Suite.
 * - Curate ground-truth validation cohorts from hospital studies or import from Radiologist Dispositions.
 * - Execute Shadow Mode Live Replay (strictly through DICOM PS3.15 De-ID Gate, zero clinical PACS/RIS dispatch)
 *   or Cached Results evaluation.
 * - Interactive SVG ROC Curve, AUC, Sens/Spec/PPV/NPV/F1, real-time Threshold Slider, 2x2 Confusion Matrix,
 *   CSV export, and click-through to Hybrid Multi-Slice DICOM Viewer on any FP/FN case.
 */
@Component({
  selector: 'app-validation-suite',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="space-y-5">
      <!-- Page Header & Privacy Governance Banner -->
      <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm flex flex-wrap items-center justify-between gap-4">
        <div>
          <div class="flex flex-wrap items-center gap-2">
            <h1 class="text-lg font-extrabold text-slate-900">
              Clinical AI Model Validation Suite (ROC / AUC / Shadow Benchmark)
            </h1>
            <span class="rounded-full bg-emerald-50 border border-emerald-300 px-2.5 py-0.5 text-[11px] font-bold text-emerald-800">
              ⛨ Zero-PHI PS3.15 Shadow Gate
            </span>
          </div>
          <p class="mt-1 text-xs text-slate-500">
            Benchmark AI vendors against hospital ground-truth cohorts. Every Shadow Live Replay runs through the on-premise DICOM PS3.15 de-identifier, cleans temporary working copies, and never modifies clinical PACS or RIS.
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2 text-xs">
          <button
            type="button"
            (click)="activeTab.set('runs')"
            [class]="activeTab() === 'runs' ? 'bg-indigo-600 text-white' : 'bg-slate-100 text-slate-700 hover:bg-slate-200'"
            class="rounded-xl px-3.5 py-2 font-bold transition">
            📊 Validation Runs &amp; ROC ({{ runs().length }})
          </button>
          <button
            type="button"
            (click)="activeTab.set('datasets')"
            [class]="activeTab() === 'datasets' ? 'bg-indigo-600 text-white' : 'bg-slate-100 text-slate-700 hover:bg-slate-200'"
            class="rounded-xl px-3.5 py-2 font-bold transition">
            🗂 Ground-Truth Datasets ({{ datasets().length }})
          </button>
          <button
            type="button"
            (click)="loadAll()"
            class="rounded-xl bg-slate-900 hover:bg-slate-800 text-white px-3 py-2 font-bold">
            ↻ Refresh
          </button>
        </div>
      </div>

      <!-- =================================================================== -->
      <!-- TAB 1: VALIDATION RUNS, ROC CURVE, THRESHOLD & CONFUSION MATRIX     -->
      <!-- =================================================================== -->
      @if (activeTab() === 'runs') {
        <!-- Launch Shadow Validation Run Card -->
        <div class="rounded-2xl border border-indigo-200 bg-indigo-50/40 p-4 shadow-sm space-y-3 text-xs">
          <div class="font-extrabold text-indigo-950 text-xs flex items-center gap-2">
            <span>▶ Launch Clinical Validation Benchmark Run</span>
            <span class="rounded bg-white border border-indigo-200 px-2 py-0.5 font-mono text-[10px] text-indigo-700">
              Shadow Mode · No PACS/RIS Dispatch
            </span>
          </div>
          <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-5 gap-3 items-end">
            <div>
              <label class="block text-[11px] font-bold text-slate-700 mb-1">Ground-Truth Dataset</label>
              <select
                [(ngModel)]="runForm.datasetId"
                class="w-full rounded-xl border border-slate-300 bg-white px-2.5 py-2 text-xs font-semibold">
                <option value="">-- Select Dataset --</option>
                @for (ds of datasets(); track ds.id) {
                  <option [value]="ds.id">{{ ds.name }} ({{ ds.totalItems }} cases · {{ ds.modality }})</option>
                }
              </select>
            </div>
            <div>
              <label class="block text-[11px] font-bold text-slate-700 mb-1">AI Vendor Connector</label>
              <select
                [(ngModel)]="runForm.vendorId"
                class="w-full rounded-xl border border-slate-300 bg-white px-2.5 py-2 text-xs font-semibold">
                <option value="">-- Select AI Vendor --</option>
                @for (v of aiVendors(); track v.id) {
                  <option [value]="v.id">{{ v.vendorName }} ({{ v.vendorCode }})</option>
                }
              </select>
            </div>
            <div>
              <label class="block text-[11px] font-bold text-slate-700 mb-1">Execution Mode</label>
              <select
                [(ngModel)]="runForm.executionMode"
                class="w-full rounded-xl border border-slate-300 bg-white px-2.5 py-2 text-xs font-semibold">
                <option value="SHADOW_LIVE_REPLAY">SHADOW_LIVE_REPLAY (PS3.15 De-ID)</option>
                <option value="CACHED_RESULTS">CACHED_RESULTS (Stored AI Results)</option>
              </select>
            </div>
            <div>
              <label class="block text-[11px] font-bold text-slate-700 mb-1">
                Initial Threshold: <span class="font-mono text-indigo-700">{{ runForm.threshold | number:'1.2-2' }}</span>
              </label>
              <input
                type="range"
                min="0"
                max="1"
                step="0.05"
                [(ngModel)]="runForm.threshold"
                class="w-full accent-indigo-600" />
            </div>
            <div>
              <button
                type="button"
                (click)="launchRun()"
                [disabled]="runningValidation() || !runForm.datasetId || !runForm.vendorId"
                class="w-full rounded-xl bg-emerald-600 hover:bg-emerald-700 disabled:opacity-50 px-4 py-2 text-xs font-extrabold text-white shadow-sm">
                {{ runningValidation() ? '⏳ Executing Shadow Replay...' : '▶ Run Validation' }}
              </button>
            </div>
          </div>
        </div>

        <div class="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <!-- Left: Historical Runs List -->
          <div class="lg:col-span-4 rounded-2xl border border-slate-200 bg-white shadow-sm overflow-hidden">
            <div class="px-4 py-3 bg-slate-50 border-b border-slate-200 font-extrabold text-slate-800 text-xs">
              Validation Run History ({{ runs().length }})
            </div>
            <div class="divide-y divide-slate-200 max-h-[680px] overflow-y-auto text-xs">
              @for (r of runs(); track r.id) {
                <button
                  type="button"
                  (click)="selectRun(r.id)"
                  [class]="selectedRun()?.id === r.id ? 'bg-indigo-50 border-l-4 border-l-indigo-600' : 'hover:bg-slate-50'"
                  class="w-full text-left p-3.5 transition space-y-1">
                  <div class="flex items-center justify-between gap-2">
                    <span class="font-extrabold text-slate-900 truncate">{{ r.datasetName }}</span>
                    <span
                      class="rounded-full px-2 py-0.5 text-[10px] font-bold shrink-0"
                      [class]="r.status === 'COMPLETED' ? 'bg-emerald-100 text-emerald-800' : 'bg-amber-100 text-amber-800'">
                      {{ r.status }}
                    </span>
                  </div>
                  <div class="text-[11px] text-slate-600">{{ r.vendorName }} · {{ r.executionMode }}</div>
                  <div class="flex items-center justify-between font-mono text-[10.5px] text-slate-500 pt-0.5">
                    <span>N={{ r.totalCases }} · Thr={{ r.threshold | number:'1.2-2' }}</span>
                    <span class="font-bold text-indigo-700">
                      AUC: {{ r.metrics.auc !== null && r.metrics.auc !== undefined ? (r.metrics.auc | number:'1.3-3') : 'N/A' }}
                    </span>
                  </div>
                </button>
              } @empty {
                <div class="p-6 text-center text-slate-500">
                  No validation runs yet. Create a ground-truth dataset and launch a Shadow Validation run above.
                </div>
              }
            </div>
          </div>

          <!-- Right: Active Validation Report -->
          <div class="lg:col-span-8 space-y-4">
            @if (selectedRun(); as run) {
              <!-- Report Header & Live Threshold Calibration Bar -->
              <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm space-y-3">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <h2 class="text-sm font-extrabold text-slate-900">
                      {{ run.datasetName }} vs. {{ run.vendorName }}
                    </h2>
                    <div class="text-[11px] text-slate-500 font-mono">
                      Mode: {{ run.executionMode }} · Run ID: {{ run.id.substring(0, 8) }} · By {{ run.createdBy }}
                    </div>
                  </div>
                  <button
                    type="button"
                    (click)="downloadRunCsv(run)"
                    class="rounded-xl bg-slate-900 hover:bg-slate-800 text-white px-3 py-1.5 text-xs font-bold">
                    ⬇ Export CSV
                  </button>
                </div>

                <!-- Interactive Operating Threshold Slider -->
                <div class="rounded-xl border border-indigo-200 bg-indigo-50/60 p-3 flex flex-wrap items-center gap-4 text-xs">
                  <div class="min-w-[190px]">
                    <div class="font-extrabold text-indigo-950">
                      Operating Threshold: <span class="font-mono text-indigo-700 text-sm">{{ activeThreshold() | number:'1.2-2' }}</span>
                    </div>
                    <div class="text-[10.5px] text-slate-600">Slide to recompute Sensitivity, Specificity &amp; Confusion Matrix live</div>
                  </div>
                  <input
                    type="range"
                    min="0"
                    max="1"
                    step="0.01"
                    [ngModel]="activeThreshold()"
                    (ngModelChange)="onThresholdSliderChange($event)"
                    class="flex-1 min-w-[180px] accent-indigo-600" />
                </div>

                <!-- 8 Clinical KPI Cards -->
                <div class="grid grid-cols-2 sm:grid-cols-4 gap-2.5 text-center">
                  <div class="rounded-xl border border-indigo-200 bg-indigo-50/50 p-2.5">
                    <div class="text-[10px] font-bold uppercase text-indigo-700">ROC AUC</div>
                    <div class="text-xl font-extrabold text-indigo-950 font-mono">{{ fmtMetric(run.metrics.auc) }}</div>
                  </div>
                  <div class="rounded-xl border border-emerald-200 bg-emerald-50/50 p-2.5">
                    <div class="text-[10px] font-bold uppercase text-emerald-700">Sensitivity (TPR)</div>
                    <div class="text-xl font-extrabold text-emerald-950 font-mono">{{ fmtPct(run.metrics.sensitivity) }}</div>
                  </div>
                  <div class="rounded-xl border border-teal-200 bg-teal-50/50 p-2.5">
                    <div class="text-[10px] font-bold uppercase text-teal-700">Specificity (TNR)</div>
                    <div class="text-xl font-extrabold text-teal-950 font-mono">{{ fmtPct(run.metrics.specificity) }}</div>
                  </div>
                  <div class="rounded-xl border border-slate-200 bg-slate-50 p-2.5">
                    <div class="text-[10px] font-bold uppercase text-slate-600">Accuracy</div>
                    <div class="text-xl font-extrabold text-slate-900 font-mono">{{ fmtPct(run.metrics.accuracy) }}</div>
                  </div>
                  <div class="rounded-xl border border-slate-200 bg-white p-2">
                    <div class="text-[10px] font-bold uppercase text-slate-500">PPV (Precision)</div>
                    <div class="text-sm font-extrabold text-slate-900 font-mono">{{ fmtPct(run.metrics.ppv) }}</div>
                  </div>
                  <div class="rounded-xl border border-slate-200 bg-white p-2">
                    <div class="text-[10px] font-bold uppercase text-slate-500">NPV</div>
                    <div class="text-sm font-extrabold text-slate-900 font-mono">{{ fmtPct(run.metrics.npv) }}</div>
                  </div>
                  <div class="rounded-xl border border-slate-200 bg-white p-2">
                    <div class="text-[10px] font-bold uppercase text-slate-500">F1 Score</div>
                    <div class="text-sm font-extrabold text-slate-900 font-mono">{{ fmtMetric(run.metrics.f1) }}</div>
                  </div>
                  <div class="rounded-xl border border-slate-200 bg-white p-2">
                    <div class="text-[10px] font-bold uppercase text-slate-500">Cohort (Pos / Neg)</div>
                    <div class="text-sm font-extrabold text-slate-900 font-mono">
                      {{ run.metrics.n }} ({{ run.metrics.positives }}+/{{ run.metrics.negatives }}-)
                    </div>
                  </div>
                </div>
              </div>

              <!-- ROC Curve SVG + 2x2 Confusion Matrix -->
              <div class="grid grid-cols-1 md:grid-cols-2 gap-4">
                <!-- Interactive SVG ROC Curve -->
                <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm space-y-2">
                  <div class="flex items-center justify-between text-xs">
                    <span class="font-extrabold text-slate-900">ROC Curve (TPR vs. FPR)</span>
                    <span class="font-mono text-[11px] font-bold text-indigo-700">
                      AUC = {{ fmtMetric(run.metrics.auc) }}
                    </span>
                  </div>
                  <svg viewBox="0 0 260 220" class="w-full h-56 bg-slate-50 rounded-xl border border-slate-200">
                    <!-- Gridlines -->
                    @for (tick of [0, 0.25, 0.5, 0.75, 1]; track tick) {
                      <line
                        [attr.x1]="36"
                        [attr.y1]="188 - tick * 164"
                        [attr.x2]="244"
                        [attr.y2]="188 - tick * 164"
                        stroke="#e2e8f0"
                        stroke-width="1" />
                      <line
                        [attr.x1]="36 + tick * 208"
                        [attr.y1]="24"
                        [attr.x2]="36 + tick * 208"
                        [attr.y2]="188"
                        stroke="#e2e8f0"
                        stroke-width="1" />
                    }
                    <!-- Diagonal Random Reference -->
                    <line x1="36" y1="188" x2="244" y2="24" stroke="#94a3b8" stroke-width="1.5" stroke-dasharray="5 4" />

                    <!-- Shaded Area + ROC Polyline -->
                    @if (rocAreaPath(run); as areaD) {
                      <path [attr.d]="areaD" fill="rgba(79, 70, 229, 0.14)" />
                    }
                    @if (rocLinePoints(run); as pts) {
                      <polyline [attr.points]="pts" fill="none" stroke="#4f46e5" stroke-width="2.5" stroke-linejoin="round" />
                    }

                    <!-- Operating Point for Current Threshold -->
                    @if (operatingPoint(run); as op) {
                      <circle [attr.cx]="op.cx" [attr.cy]="op.cy" r="6" fill="#10b981" stroke="#ffffff" stroke-width="2" />
                    }

                    <!-- Axes Labels -->
                    <text x="140" y="212" text-anchor="middle" font-size="10" fill="#475569" font-weight="700">
                      False Positive Rate (1 − Specificity)
                    </text>
                    <text x="12" y="106" text-anchor="middle" font-size="10" fill="#475569" font-weight="700" transform="rotate(-90 12 106)">
                      True Positive Rate
                    </text>
                  </svg>
                </div>

                <!-- 2x2 Confusion Matrix -->
                <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm flex flex-col justify-between space-y-3">
                  <div class="flex items-center justify-between text-xs">
                    <span class="font-extrabold text-slate-900">2×2 Confusion Matrix</span>
                    <span class="font-mono text-[11px] text-slate-500">Thr ≥ {{ activeThreshold() | number:'1.2-2' }}</span>
                  </div>
                  <div class="grid grid-cols-3 gap-2 text-center text-xs items-center">
                    <div></div>
                    <div class="font-bold text-slate-600 text-[11px]">Pred Positive</div>
                    <div class="font-bold text-slate-600 text-[11px]">Pred Negative</div>

                    <div class="font-bold text-slate-600 text-[11px] text-right pr-1">Actual Pos (1)</div>
                    <div class="rounded-xl bg-emerald-100 border border-emerald-300 p-3">
                      <div class="text-[10px] font-bold text-emerald-800">TP</div>
                      <div class="text-2xl font-extrabold text-emerald-950 font-mono">{{ run.metrics.confusion.tp }}</div>
                    </div>
                    <div class="rounded-xl bg-rose-100 border border-rose-300 p-3">
                      <div class="text-[10px] font-bold text-rose-800">FN (Missed)</div>
                      <div class="text-2xl font-extrabold text-rose-950 font-mono">{{ run.metrics.confusion.fn }}</div>
                    </div>

                    <div class="font-bold text-slate-600 text-[11px] text-right pr-1">Actual Neg (0)</div>
                    <div class="rounded-xl bg-amber-100 border border-amber-300 p-3">
                      <div class="text-[10px] font-bold text-amber-800">FP (False Alarm)</div>
                      <div class="text-2xl font-extrabold text-amber-950 font-mono">{{ run.metrics.confusion.fp }}</div>
                    </div>
                    <div class="rounded-xl bg-teal-100 border border-teal-300 p-3">
                      <div class="text-[10px] font-bold text-teal-800">TN</div>
                      <div class="text-2xl font-extrabold text-teal-950 font-mono">{{ run.metrics.confusion.tn }}</div>
                    </div>
                  </div>
                  <div class="text-[11px] text-slate-500">
                    Prevalence: <strong class="font-mono text-slate-800">{{ fmtPct(run.metrics.prevalence) }}</strong>
                  </div>
                </div>
              </div>

              <!-- Per-Case Breakdown Table -->
              <div class="rounded-2xl border border-slate-200 bg-white shadow-sm overflow-hidden">
                <div class="px-4 py-3 bg-slate-50 border-b border-slate-200 flex flex-wrap items-center justify-between gap-2 text-xs">
                  <span class="font-extrabold text-slate-900">Per-Case Clinical Breakdown ({{ filteredRunItems().length }})</span>
                  <div class="flex flex-wrap items-center gap-1">
                    @for (f of ['ALL', 'FP', 'FN', 'TP', 'TN']; track f) {
                      <button
                        type="button"
                        (click)="caseFilter.set($any(f))"
                        [class]="caseFilter() === f ? 'bg-slate-900 text-white' : 'bg-white border border-slate-300 text-slate-700'"
                        class="rounded-lg px-2 py-0.5 text-[11px] font-bold">
                        {{ f }}
                      </button>
                    }
                  </div>
                </div>
                <div class="overflow-x-auto">
                  <table class="w-full text-left text-xs">
                    <thead class="bg-slate-50 border-b border-slate-200 text-slate-600 uppercase text-[10.5px]">
                      <tr>
                        <th class="px-3 py-2">Patient / Study</th>
                        <th class="px-3 py-2">GT</th>
                        <th class="px-3 py-2">Pred Score</th>
                        <th class="px-3 py-2">Outcome</th>
                        <th class="px-3 py-2">Latency</th>
                        <th class="px-3 py-2">Inspect</th>
                      </tr>
                    </thead>
                    <tbody class="divide-y divide-slate-200">
                      @for (it of filteredRunItems(); track it.id) {
                        <tr class="hover:bg-slate-50">
                          <td class="px-3 py-2">
                            <div class="font-bold text-slate-900">{{ it.patientName }} ({{ it.patientId }})</div>
                            <div class="text-[11px] text-slate-500">{{ it.modality }} · {{ it.studyDescription }}</div>
                          </td>
                          <td class="px-3 py-2 font-mono font-bold">
                            <span [class]="it.gtLabel === 1 ? 'text-rose-700' : 'text-emerald-700'">
                              {{ it.gtLabel === 1 ? 'POS (1)' : 'NEG (0)' }}
                            </span>
                          </td>
                          <td class="px-3 py-2 font-mono font-bold text-indigo-800">{{ it.predScore | number:'1.3-3' }}</td>
                          <td class="px-3 py-2">
                            <span
                              class="rounded-full px-2 py-0.5 text-[10px] font-extrabold"
                              [class]="
                                it.gtLabel === 1 && it.predLabel === 1
                                  ? 'bg-emerald-100 text-emerald-800'
                                  : it.gtLabel === 0 && it.predLabel === 0
                                    ? 'bg-teal-100 text-teal-800'
                                    : it.gtLabel === 1 && it.predLabel === 0
                                      ? 'bg-rose-100 text-rose-800'
                                      : 'bg-amber-100 text-amber-800'
                              ">
                              {{ classifyCase(it.gtLabel, it.predLabel) }}
                            </span>
                          </td>
                          <td class="px-3 py-2 font-mono text-slate-500">{{ it.latencyMs }} ms</td>
                          <td class="px-3 py-2">
                            <button
                              type="button"
                              (click)="openStudyViewer.emit(it.studyId)"
                              class="rounded-lg bg-indigo-600 hover:bg-indigo-700 text-white px-2.5 py-1 text-[11px] font-bold whitespace-nowrap">
                              🩻 View Slices
                            </button>
                          </td>
                        </tr>
                      }
                    </tbody>
                  </table>
                </div>
              </div>
            } @else {
              <div class="rounded-2xl border border-slate-200 bg-white p-10 text-center text-slate-500 text-xs">
                Select a validation run on the left or launch a new benchmark run above to inspect ROC curves, confusion matrix, and per-case FP/FN errors.
              </div>
            }
          </div>
        </div>
      }

      <!-- =================================================================== -->
      <!-- TAB 2: VALIDATION DATASETS & GROUND-TRUTH COHORT BUILDER            -->
      <!-- =================================================================== -->
      @if (activeTab() === 'datasets') {
        <div class="grid grid-cols-1 lg:grid-cols-12 gap-5">
          <!-- Left: Create Dataset + Datasets List -->
          <div class="lg:col-span-4 space-y-4">
            <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm space-y-3 text-xs">
              <h3 class="font-extrabold text-slate-900">+ Create Validation Dataset</h3>
              <div>
                <label class="block text-[11px] font-bold text-slate-700 mb-1">Dataset Name</label>
                <input
                  type="text"
                  [(ngModel)]="datasetForm.name"
                  placeholder="e.g. Q4 Chest X-Ray Pneumothorax Cohort"
                  class="w-full rounded-xl border border-slate-300 px-3 py-1.5" />
              </div>
              <div class="grid grid-cols-2 gap-2">
                <div>
                  <label class="block text-[11px] font-bold text-slate-700 mb-1">Modality</label>
                  <select [(ngModel)]="datasetForm.modality" class="w-full rounded-xl border border-slate-300 px-2.5 py-1.5">
                    <option value="ALL">ALL</option>
                    <option value="DX">DX (X-Ray)</option>
                    <option value="CR">CR</option>
                    <option value="CT">CT</option>
                    <option value="MR">MR</option>
                  </select>
                </div>
                <div>
                  <label class="block text-[11px] font-bold text-slate-700 mb-1">Target Finding</label>
                  <input
                    type="text"
                    [(ngModel)]="datasetForm.targetFinding"
                    placeholder="Pneumothorax / ICH"
                    class="w-full rounded-xl border border-slate-300 px-2.5 py-1.5" />
                </div>
              </div>
              <div>
                <label class="block text-[11px] font-bold text-slate-700 mb-1">Description</label>
                <input
                  type="text"
                  [(ngModel)]="datasetForm.description"
                  placeholder="Curated clinical cohort..."
                  class="w-full rounded-xl border border-slate-300 px-3 py-1.5" />
              </div>
              <button
                type="button"
                (click)="createDataset()"
                [disabled]="!datasetForm.name.trim()"
                class="w-full rounded-xl bg-indigo-600 hover:bg-indigo-700 disabled:opacity-50 text-white py-2 font-bold">
                + Create Dataset
              </button>
            </div>

            <div class="rounded-2xl border border-slate-200 bg-white shadow-sm overflow-hidden text-xs">
              <div class="px-4 py-2.5 bg-slate-50 border-b border-slate-200 font-extrabold text-slate-800">
                Hospital Datasets ({{ datasets().length }})
              </div>
              <div class="divide-y divide-slate-200 max-h-[420px] overflow-y-auto">
                @for (ds of datasets(); track ds.id) {
                  <div
                    (click)="selectedDatasetId.set(ds.id)"
                    [class]="selectedDatasetId() === ds.id ? 'bg-indigo-50 border-l-4 border-l-indigo-600' : 'hover:bg-slate-50'"
                    class="p-3.5 cursor-pointer flex items-center justify-between gap-2">
                    <div class="min-w-0">
                      <div class="font-extrabold text-slate-900 truncate">{{ ds.name }}</div>
                      <div class="text-[11px] text-slate-500">
                        {{ ds.modality }} · {{ ds.targetFinding }} · {{ ds.totalItems }} cases ({{ ds.positiveItems }}+/{{ ds.negativeItems }}-)
                      </div>
                    </div>
                    <button
                      type="button"
                      (click)="deleteDataset(ds.id); $event.stopPropagation()"
                      class="rounded-lg bg-rose-50 hover:bg-rose-100 border border-rose-200 text-rose-700 px-2 py-1 text-[10px] font-bold shrink-0">
                      Delete
                    </button>
                  </div>
                } @empty {
                  <div class="p-5 text-center text-slate-500">No datasets yet.</div>
                }
              </div>
            </div>
          </div>

          <!-- Right: Selected Dataset Cohort Builder -->
          <div class="lg:col-span-8 space-y-4">
            @if (selectedDataset(); as ds) {
              <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm space-y-3 text-xs">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <h3 class="text-sm font-extrabold text-slate-900">{{ ds.name }}</h3>
                    <div class="text-[11px] text-slate-500">
                      Target: <strong>{{ ds.targetFinding }}</strong> · {{ ds.totalItems }} total ({{ ds.positiveItems }} Positive / {{ ds.negativeItems }} Negative)
                    </div>
                  </div>
                  <div class="flex flex-wrap items-center gap-2">
                    <button
                      type="button"
                      (click)="importDispositions(ds.id)"
                      class="rounded-xl bg-emerald-600 hover:bg-emerald-700 text-white px-3 py-1.5 font-bold">
                      ⚡ Import Radiologist Dispositions
                    </button>
                    <button
                      type="button"
                      (click)="jumpToRunWithDataset(ds.id)"
                      class="rounded-xl bg-indigo-600 hover:bg-indigo-700 text-white px-3 py-1.5 font-bold">
                      ▶ Benchmark This Dataset
                    </button>
                  </div>
                </div>

                <!-- Cohort Cases Table -->
                <div class="overflow-x-auto rounded-xl border border-slate-200">
                  <table class="w-full text-left text-xs">
                    <thead class="bg-slate-50 border-b border-slate-200 text-slate-600 uppercase text-[10.5px]">
                      <tr>
                        <th class="px-3 py-2">Patient / Study</th>
                        <th class="px-3 py-2">Ground Truth</th>
                        <th class="px-3 py-2">Source</th>
                        <th class="px-3 py-2">Actions</th>
                      </tr>
                    </thead>
                    <tbody class="divide-y divide-slate-200">
                      @for (item of ds.items; track item.id) {
                        <tr class="hover:bg-slate-50">
                          <td class="px-3 py-2">
                            <div class="font-bold text-slate-900">{{ item.patientName }} ({{ item.patientId }})</div>
                            <div class="text-[11px] text-slate-500">{{ item.modality }} · {{ item.studyDescription }}</div>
                          </td>
                          <td class="px-3 py-2">
                            <span
                              class="rounded-full px-2 py-0.5 text-[10.5px] font-extrabold"
                              [class]="item.groundTruthLabel === 1 ? 'bg-rose-100 text-rose-800' : 'bg-emerald-100 text-emerald-800'">
                              {{ item.groundTruthLabel === 1 ? 'POSITIVE (1)' : 'NEGATIVE (0)' }}
                            </span>
                          </td>
                          <td class="px-3 py-2 font-mono text-[11px] text-slate-500">{{ item.groundTruthSource }}</td>
                          <td class="px-3 py-2 flex items-center gap-1.5">
                            <button
                              type="button"
                              (click)="openStudyViewer.emit(item.studyId)"
                              class="rounded bg-indigo-50 border border-indigo-200 text-indigo-800 px-2 py-0.5 text-[11px] font-bold">
                              View
                            </button>
                            <button
                              type="button"
                              (click)="removeDatasetItem(ds.id, item.id)"
                              class="rounded bg-rose-50 border border-rose-200 text-rose-700 px-2 py-0.5 text-[11px] font-bold">
                              Remove
                            </button>
                          </td>
                        </tr>
                      } @empty {
                        <tr>
                          <td colspan="4" class="px-4 py-5 text-center text-slate-500">
                            No studies labeled in this dataset yet. Add studies below or click "Import Radiologist Dispositions".
                          </td>
                        </tr>
                      }
                    </tbody>
                  </table>
                </div>

                <!-- Quick Add Hospital Studies to Dataset -->
                <div class="pt-2 space-y-2">
                  <div class="font-extrabold text-slate-800">Add Hospital Studies to "{{ ds.name }}"</div>
                  <div class="max-h-56 overflow-y-auto rounded-xl border border-slate-200 divide-y divide-slate-100">
                    @for (s of availableStudiesForDataset(); track s.id) {
                      <div class="px-3 py-2 flex items-center justify-between gap-2 hover:bg-slate-50">
                        <div class="min-w-0">
                          <div class="font-bold text-slate-900 truncate">
                            {{ s.patientName || 'UNKNOWN' }} ({{ s.patientId || 'N/A' }}) · {{ s.modality }}
                          </div>
                          <div class="text-[11px] text-slate-500 truncate">{{ s.studyDescription }}</div>
                        </div>
                        <div class="flex items-center gap-1.5 shrink-0">
                          <button
                            type="button"
                            (click)="addStudyToDataset(ds.id, s.id, 1)"
                            class="rounded-lg bg-rose-600 hover:bg-rose-700 text-white px-2.5 py-1 text-[11px] font-bold">
                            + Positive (1)
                          </button>
                          <button
                            type="button"
                            (click)="addStudyToDataset(ds.id, s.id, 0)"
                            class="rounded-lg bg-emerald-600 hover:bg-emerald-700 text-white px-2.5 py-1 text-[11px] font-bold">
                            + Negative (0)
                          </button>
                        </div>
                      </div>
                    } @empty {
                      <div class="p-4 text-center text-slate-500">All hospital studies are already added to this dataset.</div>
                    }
                  </div>
                </div>
              </div>
            } @else {
              <div class="rounded-2xl border border-slate-200 bg-white p-10 text-center text-slate-500 text-xs">
                Select or create a validation dataset on the left to build your clinical ground-truth cohort.
              </div>
            }
          </div>
        </div>
      }
    </div>
  `
})
export class ValidationSuiteComponent implements OnChanges {
  private readonly http = inject(HttpClient);

  @Input({ required: true }) siteId!: string;
  @Input() studies: StudyRecord[] = [];
  @Input() vendors: VendorConfig[] = [];
  @Input() vendorMetrics: VendorMetricRow[] = [];

  @Output() openStudyViewer = new EventEmitter<string>();
  @Output() toast = new EventEmitter<{ type: 'success' | 'error' | 'warning' | 'info'; title: string; message: string }>();

  readonly activeTab = signal<'runs' | 'datasets'>('runs');
  readonly datasets = signal<ValidationDatasetView[]>([]);
  readonly runs = signal<ValidationRunView[]>([]);
  readonly selectedDatasetId = signal<string | null>(null);
  readonly selectedRun = signal<ValidationRunView | null>(null);
  readonly activeThreshold = signal<number>(0.5);
  readonly caseFilter = signal<'ALL' | 'FP' | 'FN' | 'TP' | 'TN'>('ALL');
  readonly runningValidation = signal<boolean>(false);

  datasetForm = {
    name: '',
    modality: 'DX',
    targetFinding: 'Primary Finding',
    description: ''
  };

  runForm = {
    datasetId: '',
    vendorId: '',
    executionMode: 'SHADOW_LIVE_REPLAY',
    threshold: 0.5
  };

  readonly aiVendors = computed(() => {
    const map = new Map<string, { id: string; vendorName: string; vendorCode: string }>();
    for (const v of this.vendors || []) {
      if (v.id && v.destinationType !== 'DICOM_ROUTER') {
        map.set(v.id, { id: v.id, vendorName: v.vendorName, vendorCode: v.vendorCode });
      }
    }
    for (const m of this.vendorMetrics || []) {
      if (m.vendorId && m.destinationType !== 'DICOM_ROUTER' && !map.has(m.vendorId)) {
        map.set(m.vendorId, { id: m.vendorId, vendorName: m.vendorName, vendorCode: m.vendorCode });
      }
    }
    return Array.from(map.values());
  });

  readonly selectedDataset = computed<ValidationDatasetView | null>(() => {
    const id = this.selectedDatasetId();
    return this.datasets().find((d) => d.id === id) || this.datasets()[0] || null;
  });

  readonly availableStudiesForDataset = computed<StudyRecord[]>(() => {
    const ds = this.selectedDataset();
    const existing = new Set((ds?.items || []).map((i) => i.studyId));
    return (this.studies || []).filter((s) => !existing.has(s.id));
  });

  readonly filteredRunItems = computed(() => {
    const run = this.selectedRun();
    if (!run || !run.items) return [];
    const f = this.caseFilter();
    if (f === 'ALL') return run.items;
    return run.items.filter((it) => this.classifyCase(it.gtLabel, it.predLabel) === f);
  });

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['siteId'] && this.siteId) {
      this.loadAll();
    }
    if ((changes['vendors'] || changes['vendorMetrics']) && !this.runForm.vendorId && this.aiVendors().length > 0) {
      this.runForm.vendorId = this.aiVendors()[0].id || '';
    }
  }

  loadAll(): void {
    this.http.get<ValidationDatasetView[]>(`/api/v1/validation/datasets?siteId=${this.siteId}`).subscribe({
      next: (list) => {
        this.datasets.set(list);
        if (list.length > 0) {
          if (!this.selectedDatasetId()) this.selectedDatasetId.set(list[0].id);
          if (!this.runForm.datasetId) this.runForm.datasetId = list[0].id;
        }
      },
      error: () => {}
    });

    this.http.get<ValidationRunView[]>(`/api/v1/validation/runs?siteId=${this.siteId}`).subscribe({
      next: (list) => {
        this.runs.set(list);
        if (list.length > 0 && !this.selectedRun()) {
          this.selectRun(list[0].id);
        }
      },
      error: () => {}
    });
  }

  createDataset(): void {
    if (!this.datasetForm.name.trim()) return;
    this.http
      .post(`/api/v1/validation/datasets?siteId=${this.siteId}`, this.datasetForm)
      .subscribe({
        next: (created: any) => {
          this.datasetForm = { name: '', modality: 'DX', targetFinding: 'Primary Finding', description: '' };
          if (created?.id) {
            this.selectedDatasetId.set(created.id);
            this.runForm.datasetId = created.id;
          }
          this.toast.emit({
            type: 'success',
            title: 'Validation Dataset Created',
            message: `Dataset "${created?.name || ''}" ready for ground-truth labeling.`
          });
          this.loadAll();
        },
        error: (err) => this.emitError('Create Dataset Failed', err)
      });
  }

  deleteDataset(datasetId: string): void {
    this.http.delete(`/api/v1/validation/datasets/${datasetId}?siteId=${this.siteId}`).subscribe({
      next: () => {
        if (this.selectedDatasetId() === datasetId) this.selectedDatasetId.set(null);
        this.toast.emit({ type: 'info', title: 'Dataset Deleted', message: 'Validation dataset removed.' });
        this.loadAll();
      },
      error: (err) => this.emitError('Delete Dataset Failed', err)
    });
  }

  addStudyToDataset(datasetId: string, studyId: string, groundTruthLabel: number): void {
    this.http
      .post(`/api/v1/validation/datasets/${datasetId}/items?siteId=${this.siteId}`, [
        { studyId, groundTruthLabel, notes: groundTruthLabel === 1 ? 'Positive finding' : 'Negative control' }
      ])
      .subscribe({
        next: () => {
          this.loadAll();
        },
        error: (err) => this.emitError('Add Study Failed', err)
      });
  }

  removeDatasetItem(datasetId: string, itemId: string): void {
    this.http.delete(`/api/v1/validation/datasets/${datasetId}/items/${itemId}?siteId=${this.siteId}`).subscribe({
      next: () => this.loadAll(),
      error: (err) => this.emitError('Remove Case Failed', err)
    });
  }

  importDispositions(datasetId: string): void {
    this.http
      .post<{ imported: number }>(`/api/v1/validation/datasets/${datasetId}/import-dispositions?siteId=${this.siteId}`, {})
      .subscribe({
        next: (res) => {
          this.toast.emit({
            type: 'success',
            title: 'Radiologist Dispositions Imported',
            message: `Imported ${res.imported} labeled study(ies) from Radiologist Dispositions.`
          });
          this.loadAll();
        },
        error: (err) => this.emitError('Import Failed', err)
      });
  }

  jumpToRunWithDataset(datasetId: string): void {
    this.runForm.datasetId = datasetId;
    if (!this.runForm.vendorId && this.aiVendors().length > 0) {
      this.runForm.vendorId = this.aiVendors()[0].id || '';
    }
    this.activeTab.set('runs');
  }

  launchRun(): void {
    if (!this.runForm.datasetId || !this.runForm.vendorId || this.runningValidation()) return;
    this.runningValidation.set(true);
    this.http
      .post<ValidationRunView>(`/api/v1/validation/runs?siteId=${this.siteId}`, {
        datasetId: this.runForm.datasetId,
        vendorId: this.runForm.vendorId,
        executionMode: this.runForm.executionMode,
        threshold: Number(this.runForm.threshold)
      })
      .subscribe({
        next: (run) => {
          this.runningValidation.set(false);
          this.selectedRun.set(run);
          this.activeThreshold.set(run.threshold);
          this.toast.emit({
            type: 'success',
            title: 'Shadow Validation Completed',
            message: `${run.completedCases}/${run.totalCases} cases scored via PS3.15 De-ID Shadow Gate.`
          });
          this.loadAll();
        },
        error: (err) => {
          this.runningValidation.set(false);
          this.emitError('Validation Run Failed', err);
        }
      });
  }

  selectRun(runId: string, threshold?: number): void {
    const thrParam = threshold !== undefined ? `&threshold=${threshold}` : '';
    this.http
      .get<ValidationRunView>(`/api/v1/validation/runs/${runId}?siteId=${this.siteId}${thrParam}`)
      .subscribe({
        next: (detail) => {
          this.selectedRun.set(detail);
          this.activeThreshold.set(detail.threshold);
        },
        error: () => {}
      });
  }

  onThresholdSliderChange(val: number): void {
    const next = Math.round(Number(val) * 100) / 100;
    this.activeThreshold.set(next);
    const run = this.selectedRun();
    if (run) {
      this.selectRun(run.id, next);
    }
  }

  downloadRunCsv(run: ValidationRunView): void {
    const url = `/api/v1/validation/runs/${run.id}/export.csv?siteId=${this.siteId}&threshold=${this.activeThreshold()}`;
    this.http.get(url, { responseType: 'blob' }).subscribe({
      next: (blob) => {
        const objUrl = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = objUrl;
        a.download = `validation-run-${run.id.substring(0, 8)}.csv`;
        a.click();
        URL.revokeObjectURL(objUrl);
      },
      error: (err) => this.emitError('CSV Export Failed', err)
    });
  }

  rocLinePoints(run: ValidationRunView): string {
    const pts = run.metrics?.roc || [];
    if (pts.length < 2) return '';
    return pts.map((p) => `${(36 + p.fpr * 208).toFixed(1)},${(188 - p.tpr * 164).toFixed(1)}`).join(' ');
  }

  rocAreaPath(run: ValidationRunView): string {
    const pts = run.metrics?.roc || [];
    if (pts.length < 2) return '';
    const coords = pts.map((p) => `${(36 + p.fpr * 208).toFixed(1)} ${(188 - p.tpr * 164).toFixed(1)}`);
    return `M 36 188 L ${coords.join(' L ')} L 244 188 Z`;
  }

  operatingPoint(run: ValidationRunView): { cx: number; cy: number } | null {
    const m = run.metrics;
    if (!m || m.sensitivity === null || m.sensitivity === undefined || m.specificity === null || m.specificity === undefined) {
      return null;
    }
    const fpr = 1 - m.specificity;
    const tpr = m.sensitivity;
    return {
      cx: 36 + fpr * 208,
      cy: 188 - tpr * 164
    };
  }

  classifyCase(gt: number, pred: number): 'TP' | 'FP' | 'TN' | 'FN' {
    if (gt === 1 && pred === 1) return 'TP';
    if (gt === 0 && pred === 1) return 'FP';
    if (gt === 1 && pred === 0) return 'FN';
    return 'TN';
  }

  fmtMetric(v: number | null | undefined): string {
    return v === null || v === undefined ? 'N/A' : v.toFixed(3);
  }

  fmtPct(v: number | null | undefined): string {
    return v === null || v === undefined ? 'N/A' : `${(v * 100).toFixed(1)}%`;
  }

  private emitError(title: string, err: any): void {
    const msg = err?.error?.message || err?.error?.detail || 'Request failed.';
    this.toast.emit({ type: 'error', title, message: msg });
  }
}
