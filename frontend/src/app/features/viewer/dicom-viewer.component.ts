import {
  Component,
  HostListener,
  Input,
  OnChanges,
  OnDestroy,
  SimpleChanges,
  computed,
  inject,
  signal
} from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import {
  AiResultOverlayGroup,
  OverlayGeometry,
  ViewerInstance,
  ViewerSeries,
  ViewerStudyManifest
} from '../../app.models';

/**
 * Feature #2: Hybrid Multi-Slice Web DICOM Viewer with Client SVG Vector AI Overlays.
 * - Server renders lossless PNG slices strictly on-premise (zero raw PHI DICOM tags sent to browser).
 * - Client provides instant slice scrubbing, wheel/keyboard navigation, prefetching,
 *   WL/WW presets + custom sliders, grayscale invert, zoom/pan, and clickable SVG AI bounding boxes.
 * - Enforces mandatory "AI-generated – not verified" governance labeling on all AI overlays.
 */
@Component({
  selector: 'app-dicom-viewer',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="rounded-2xl border border-slate-800 bg-slate-950 text-slate-100 overflow-hidden shadow-xl flex flex-col">
      <!-- Top Clinical Toolbar -->
      <div class="px-4 py-2.5 bg-slate-900 border-b border-slate-800 flex flex-wrap items-center justify-between gap-2 text-xs">
        <div class="flex flex-wrap items-center gap-2">
          <span class="rounded-lg bg-emerald-500/20 border border-emerald-400/40 text-emerald-300 px-2 py-0.5 font-mono text-[10px] font-bold">
            HYBRID ON-PREM VIEWER
          </span>
          @if (manifest(); as m) {
            <span class="font-extrabold text-white">{{ m.patientName }}</span>
            <span class="font-mono text-slate-400">ID: {{ m.patientId || 'N/A' }}</span>
            <span class="rounded bg-indigo-500/20 border border-indigo-400/40 text-indigo-200 px-1.5 py-0.5 font-mono text-[10px] font-bold">
              {{ m.modality }}
            </span>
            <span class="text-slate-300 truncate max-w-[260px]">{{ m.studyDescription }}</span>
          }
        </div>

        <!-- Viewport Controls -->
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            (click)="adjustZoom(-0.25)"
            title="Zoom Out"
            class="rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-700 px-2 py-1 font-mono font-bold text-slate-200">
            −
          </button>
          <span class="font-mono text-[11px] text-slate-300 w-11 text-center">{{ Math.round(zoom() * 100) }}%</span>
          <button
            type="button"
            (click)="adjustZoom(0.25)"
            title="Zoom In"
            class="rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-700 px-2 py-1 font-mono font-bold text-slate-200">
            +
          </button>
          <button
            type="button"
            (click)="resetTransform()"
            class="rounded-lg bg-slate-800 hover:bg-slate-700 border border-slate-700 px-2 py-1 text-[11px] font-semibold text-slate-200">
            Reset
          </button>
          <button
            type="button"
            (click)="toggleInvert()"
            [class]="invert() ? 'bg-amber-500 text-slate-950 border-amber-400' : 'bg-slate-800 text-slate-200 border-slate-700 hover:bg-slate-700'"
            class="rounded-lg border px-2.5 py-1 text-[11px] font-bold">
            ◐ Invert
          </button>
          <button
            type="button"
            (click)="showOverlays.set(!showOverlays())"
            [class]="showOverlays() ? 'bg-indigo-600 text-white border-indigo-500' : 'bg-slate-800 text-slate-300 border-slate-700'"
            class="rounded-lg border px-2.5 py-1 text-[11px] font-bold">
            {{ showOverlays() ? '◉ AI Overlays ON' : '○ AI Overlays OFF' }}
          </button>
        </div>
      </div>

      <!-- Window/Level Presets & Series Selector Bar -->
      @if (manifest(); as m) {
        <div class="px-4 py-2 bg-slate-900/70 border-b border-slate-800 flex flex-wrap items-center justify-between gap-3 text-[11px]">
          <!-- Presets -->
          <div class="flex flex-wrap items-center gap-1.5">
            <span class="text-slate-400 font-bold uppercase text-[10px] mr-1">W/L Preset:</span>
            @for (p of m.presets; track p.code) {
              <button
                type="button"
                (click)="selectPreset(p.code, p.windowCenter, p.windowWidth)"
                [class]="
                  activePreset() === p.code && !customWindowActive()
                    ? 'bg-emerald-600 text-white border-emerald-500'
                    : 'bg-slate-800 text-slate-300 border-slate-700 hover:bg-slate-700'
                "
                class="rounded-lg border px-2 py-0.5 font-semibold transition">
                {{ p.code === 'SOFT_TISSUE' ? 'Soft Tissue' : p.code === 'CHEST_XRAY' ? 'X-Ray' : p.code }}
              </button>
            }
          </div>

          <!-- Custom WC / WW Inputs -->
          <div class="flex flex-wrap items-center gap-2 font-mono">
            <label class="flex items-center gap-1 text-slate-300">
              <span class="text-slate-400">WC</span>
              <input
                type="number"
                [ngModel]="customWc()"
                (ngModelChange)="onCustomWindowChange($event, customWw())"
                placeholder="Auto"
                class="w-16 rounded bg-slate-800 border border-slate-700 px-1.5 py-0.5 text-[11px] text-white" />
            </label>
            <label class="flex items-center gap-1 text-slate-300">
              <span class="text-slate-400">WW</span>
              <input
                type="number"
                min="1"
                [ngModel]="customWw()"
                (ngModelChange)="onCustomWindowChange(customWc(), $event)"
                placeholder="Auto"
                class="w-16 rounded bg-slate-800 border border-slate-700 px-1.5 py-0.5 text-[11px] text-white" />
            </label>
          </div>
        </div>

        <!-- Series Tabs (if multi-series) -->
        @if (m.series.length > 0) {
          <div class="px-4 py-1.5 bg-slate-950 border-b border-slate-800 flex items-center gap-1.5 overflow-x-auto text-[11px]">
            <span class="text-slate-500 font-bold uppercase text-[10px] shrink-0">Series ({{ m.series.length }}):</span>
            @for (ser of m.series; track ser.seriesInstanceUid; let sIdx = $index) {
              <button
                type="button"
                (click)="selectSeries(sIdx)"
                [class]="
                  selectedSeriesIndex() === sIdx
                    ? 'bg-indigo-600 text-white border-indigo-400'
                    : 'bg-slate-900 text-slate-300 border-slate-800 hover:bg-slate-800'
                "
                class="rounded-lg border px-2.5 py-1 font-semibold whitespace-nowrap shrink-0">
                #{{ ser.seriesNumber }} {{ ser.seriesDescription || ser.modality }} ({{ ser.instanceCount }} imgs)
              </button>
            }
          </div>
        }
      }

      <!-- Main Split Workspace: Viewport + AI Findings Sidebar -->
      <div class="grid grid-cols-1 lg:grid-cols-12 min-h-[480px]">
        <!-- Central Radiology Viewport -->
        <div class="lg:col-span-8 xl:col-span-9 relative bg-black flex flex-col justify-between select-none">
          @if (loadingManifest()) {
            <div class="flex-1 flex items-center justify-center p-12 text-slate-400 text-sm">
              ⏳ Loading study manifest &amp; rendering lossless DICOM pixel slice...
            </div>
          } @else if (errorMessage()) {
            <div class="flex-1 flex items-center justify-center p-12 text-rose-400 text-sm font-semibold">
              ✕ {{ errorMessage() }}
            </div>
          } @else if (!currentInstance()) {
            <div class="flex-1 flex items-center justify-center p-12 text-slate-400 text-sm">
              No DICOM instances found in Original Repository for this study.
            </div>
          } @else {
            <!-- Interactive Image + SVG Overlay Stage -->
            <div
              class="relative flex-1 min-h-[420px] max-h-[600px] overflow-hidden flex items-center justify-center cursor-grab active:cursor-grabbing"
              (wheel)="onViewportWheel($event)"
              (mousedown)="onPanStart($event)"
              (mousemove)="onPanMove($event)"
              (mouseup)="onPanEnd()"
              (mouseleave)="onPanEnd()">

              <!-- Top-Left Clinical HUD -->
              <div class="pointer-events-none absolute top-2.5 left-3 z-20 font-mono text-[10.5px] leading-snug text-emerald-300 drop-shadow">
                <div>SLICE {{ selectedSliceIndex() + 1 }} / {{ currentSeries()?.instances?.length || 1 }} (Inst #{{ currentInstance()!.instanceNumber }})</div>
                @if (currentInstance()!.sliceLocation !== null && currentInstance()!.sliceLocation !== undefined) {
                  <div>LOC: {{ currentInstance()!.sliceLocation | number:'1.1-1' }} mm · THK: {{ currentInstance()!.sliceThicknessMm || '—' }} mm</div>
                }
                <div>{{ currentInstance()!.cols }}×{{ currentInstance()!.rows }} · {{ currentInstance()!.photometricInterpretation }}</div>
              </div>

              <!-- Top-Right Mandatory AI Clinical Governance Badge -->
              @if (hasAiResults()) {
                <div class="pointer-events-none absolute top-2.5 right-3 z-20 flex flex-col items-end gap-1">
                  <span class="rounded-lg bg-amber-500/90 text-slate-950 px-2.5 py-1 text-[10.5px] font-extrabold shadow">
                    ⚠ AI-generated – not verified
                  </span>
                  <span class="rounded bg-slate-900/80 border border-slate-700 text-slate-200 px-2 py-0.5 font-mono text-[10px]">
                    {{ activeOverlayGeometries().length }} vector overlay(s)
                  </span>
                </div>
              }

              <!-- Rendered PNG + Aligned SVG Vector Layer -->
              <div
                class="relative inline-block transition-transform duration-75"
                [style.transform]="'translate(' + panX() + 'px,' + panY() + 'px) scale(' + zoom() + ')'">
                @if (sliceImageUrl()) {
                  <img
                    [src]="sliceImageUrl()"
                    alt="Server-rendered DICOM slice"
                    draggable="false"
                    class="block max-h-[540px] max-w-full object-contain pointer-events-none" />
                } @else {
                  <div class="w-[420px] h-[420px] flex items-center justify-center text-slate-500 font-mono text-xs">
                    Rendering slice...
                  </div>
                }

                <!-- Client-side SVG Vector AI Overlay Layer -->
                @if (showOverlays() && activeOverlayGeometries().length > 0 && currentInstance(); as inst) {
                  <svg
                    class="absolute inset-0 w-full h-full z-10"
                    [attr.viewBox]="'0 0 ' + inst.cols + ' ' + inst.rows"
                    preserveAspectRatio="none">
                    @for (ov of activeOverlayGeometries(); track ov.id) {
                      @let rect = toPixelRect(ov, inst.cols, inst.rows);
                      @let stroke = severityColor(ov.severity);
                      @let isHighlighted = highlightedOverlayId() === ov.id;
                      <g
                        class="cursor-pointer"
                        (click)="highlightedOverlayId.set(isHighlighted ? null : ov.id); $event.stopPropagation()">
                        @if (ov.shape === 'MARKER') {
                          <circle
                            [attr.cx]="rect.x + rect.w / 2"
                            [attr.cy]="rect.y + rect.h / 2"
                            [attr.r]="Math.max(inst.cols, inst.rows) * 0.035"
                            [attr.stroke]="stroke"
                            [attr.stroke-width]="isHighlighted ? 4 : 2.5"
                            fill="rgba(16, 185, 129, 0.14)" />
                        } @else {
                          <rect
                            [attr.x]="rect.x"
                            [attr.y]="rect.y"
                            [attr.width]="rect.w"
                            [attr.height]="rect.h"
                            [attr.stroke]="stroke"
                            [attr.stroke-width]="isHighlighted ? 4.5 : 2.5"
                            [attr.stroke-dasharray]="isHighlighted ? '' : '8 4'"
                            [attr.fill]="isHighlighted ? 'rgba(244, 63, 94, 0.18)' : 'rgba(99, 102, 241, 0.08)'" />
                        }
                        <rect
                          [attr.x]="rect.x"
                          [attr.y]="Math.max(4, rect.y - 22)"
                          [attr.width]="Math.min(inst.cols - rect.x, Math.max(96, (ov.label.length + 7) * 7.5))"
                          height="20"
                          rx="4"
                          [attr.fill]="stroke"
                          fill-opacity="0.92" />
                        <text
                          [attr.x]="rect.x + 6"
                          [attr.y]="Math.max(18, rect.y - 8)"
                          fill="#ffffff"
                          font-size="12"
                          font-weight="700"
                          font-family="ui-monospace, monospace">
                          {{ ov.label }} ({{ Math.round(ov.confidence * 100) }}%)
                        </text>
                      </g>
                    }
                  </svg>
                }
              </div>

              @if (loadingSlice()) {
                <div class="pointer-events-none absolute bottom-3 right-3 rounded-lg bg-slate-900/90 border border-slate-700 px-2.5 py-1 text-[10.5px] font-mono text-emerald-300">
                  ⏳ Rendering...
                </div>
              }
            </div>

            <!-- Bottom Slice & Multi-Frame Scrubber Bar -->
            <div class="px-4 py-2.5 bg-slate-900 border-t border-slate-800 flex flex-wrap items-center gap-3 text-xs">
              <div class="flex items-center gap-1.5">
                <button
                  type="button"
                  (click)="stepSlice(-1)"
                  [disabled]="selectedSliceIndex() <= 0"
                  class="rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-40 px-2.5 py-1 font-bold text-slate-200">
                  ◀ Prev
                </button>
                <button
                  type="button"
                  (click)="stepSlice(1)"
                  [disabled]="selectedSliceIndex() >= (currentSeries()?.instances?.length || 1) - 1"
                  class="rounded-lg bg-slate-800 hover:bg-slate-700 disabled:opacity-40 px-2.5 py-1 font-bold text-slate-200">
                  Next ▶
                </button>
              </div>

              <div class="flex-1 min-w-[180px] flex items-center gap-2">
                <span class="font-mono text-[11px] text-slate-400 whitespace-nowrap">
                  Slice {{ selectedSliceIndex() + 1 }}/{{ currentSeries()?.instances?.length || 1 }}
                </span>
                <input
                  type="range"
                  min="0"
                  [max]="Math.max(0, (currentSeries()?.instances?.length || 1) - 1)"
                  [ngModel]="selectedSliceIndex()"
                  (ngModelChange)="selectSlice($event)"
                  class="flex-1 accent-emerald-500" />
              </div>

              @if ((currentInstance()?.numberOfFrames || 1) > 1) {
                <div class="flex items-center gap-2">
                  <span class="font-mono text-[11px] text-amber-300 whitespace-nowrap">
                    Frame {{ selectedFrame() + 1 }}/{{ currentInstance()!.numberOfFrames }}
                  </span>
                  <input
                    type="range"
                    min="0"
                    [max]="currentInstance()!.numberOfFrames - 1"
                    [ngModel]="selectedFrame()"
                    (ngModelChange)="selectFrame($event)"
                    class="w-24 accent-amber-400" />
                </div>
              }
              <span class="text-[10.5px] text-slate-400 hidden sm:inline">Scroll wheel or ↑/↓ keys to scrub</span>
            </div>
          }
        </div>

        <!-- Right AI Overlays & Findings Panel -->
        <div class="lg:col-span-4 xl:col-span-3 bg-slate-900 border-t lg:border-t-0 lg:border-l border-slate-800 p-3.5 overflow-y-auto max-h-[620px] space-y-3 text-xs">
          <div class="flex items-center justify-between">
            <h4 class="font-extrabold text-slate-100 uppercase tracking-wider text-[11px]">
              AI Findings &amp; Overlays
            </h4>
            <span class="rounded-full bg-slate-800 text-slate-300 px-2 py-0.5 font-mono text-[10px]">
              {{ manifest()?.aiOverlays?.length || 0 }} result(s)
            </span>
          </div>

          @if (!manifest() || manifest()!.aiOverlays.length === 0) {
            <div class="rounded-xl border border-slate-800 bg-slate-950/70 p-4 text-slate-400 text-[11px] space-y-1">
              <div class="font-bold text-slate-300">No AI Findings Yet</div>
              <div>
                Route this study to an AI vendor or Grok Vision to populate interactive SVG bounding-box overlays and draft impressions.
              </div>
            </div>
          } @else {
            @for (grp of manifest()!.aiOverlays; track grp.resultId) {
              <div class="rounded-xl border border-slate-700 bg-slate-950/90 p-3 space-y-2.5">
                <div class="flex items-start justify-between gap-2">
                  <div>
                    <div class="font-extrabold text-white text-xs">{{ grp.modelName }}</div>
                    <div class="font-mono text-[10px] text-slate-400">
                      {{ grp.modelVersion }} · {{ grp.generatedBy || 'AI Vendor' }}
                    </div>
                  </div>
                  <span
                    class="rounded-md px-2 py-0.5 text-[10px] font-extrabold shrink-0"
                    [class]="
                      grp.urgencyLevel === 'STAT' || grp.urgencyLevel === 'CRITICAL'
                        ? 'bg-rose-600 text-white'
                        : grp.positive
                          ? 'bg-amber-500/20 text-amber-300 border border-amber-500/50'
                          : 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/50'
                    ">
                    {{ grp.urgencyLevel || (grp.positive ? 'ABNORMAL' : 'ROUTINE') }}
                  </span>
                </div>

                <div class="rounded-lg bg-amber-500/10 border border-amber-400/30 px-2 py-1 text-[10px] font-bold text-amber-200">
                  {{ grp.seriesDescriptionLabel || 'AI-generated – not verified' }}
                </div>

                @if (grp.impressionDraft) {
                  <div class="text-[11px] text-slate-200 leading-relaxed bg-slate-900 rounded-lg p-2 border border-slate-800">
                    <span class="font-bold text-indigo-300">Draft Impression:</span> {{ grp.impressionDraft }}
                  </div>
                }

                <div class="space-y-1.5">
                  @for (ov of grp.overlays; track ov.id) {
                    <button
                      type="button"
                      (click)="focusOverlay(ov)"
                      [class]="
                        highlightedOverlayId() === ov.id
                          ? 'border-rose-400 bg-rose-950/40'
                          : 'border-slate-800 bg-slate-900/70 hover:border-slate-600'
                      "
                      class="w-full text-left rounded-lg border p-2 transition space-y-0.5">
                      <div class="flex items-center justify-between gap-1">
                        <span class="font-bold text-slate-100 text-[11px]">{{ ov.label }}</span>
                        <span
                          class="rounded px-1.5 py-0.5 font-mono text-[10px] font-bold text-white"
                          [style.background-color]="severityColor(ov.severity)">
                          {{ ov.severity }} · {{ Math.round(ov.confidence * 100) }}%
                        </span>
                      </div>
                      @if (ov.observation) {
                        <div class="text-[10.5px] text-slate-400 leading-snug">{{ ov.observation }}</div>
                      }
                    </button>
                  }
                </div>
              </div>
            }
          }
        </div>
      </div>
    </div>
  `
})
export class DicomViewerComponent implements OnChanges, OnDestroy {
  private readonly http = inject(HttpClient);
  protected readonly Math = Math;

  @Input({ required: true }) studyId!: string;
  @Input({ required: true }) siteId!: string;

  readonly manifest = signal<ViewerStudyManifest | null>(null);
  readonly loadingManifest = signal<boolean>(false);
  readonly loadingSlice = signal<boolean>(false);
  readonly errorMessage = signal<string>('');

  readonly selectedSeriesIndex = signal<number>(0);
  readonly selectedSliceIndex = signal<number>(0);
  readonly selectedFrame = signal<number>(0);

  readonly activePreset = signal<string>('DEFAULT');
  readonly customWindowActive = signal<boolean>(false);
  readonly customWc = signal<number | null>(null);
  readonly customWw = signal<number | null>(null);
  readonly invert = signal<boolean>(false);

  readonly zoom = signal<number>(1);
  readonly panX = signal<number>(0);
  readonly panY = signal<number>(0);
  private panning = false;
  private panStartX = 0;
  private panStartY = 0;

  readonly showOverlays = signal<boolean>(true);
  readonly highlightedOverlayId = signal<string | null>(null);
  readonly sliceImageUrl = signal<string>('');

  private readonly blobCache = new Map<string, string>();
  private renderCounter = 0;

  readonly currentSeries = computed<ViewerSeries | null>(() => {
    const m = this.manifest();
    if (!m || !m.series || m.series.length === 0) return null;
    return m.series[this.selectedSeriesIndex()] || m.series[0];
  });

  readonly currentInstance = computed<ViewerInstance | null>(() => {
    const ser = this.currentSeries();
    if (!ser || !ser.instances || ser.instances.length === 0) return null;
    return ser.instances[this.selectedSliceIndex()] || ser.instances[0];
  });

  readonly hasAiResults = computed<boolean>(() => {
    const m = this.manifest();
    return Boolean(m && m.aiOverlays && m.aiOverlays.length > 0);
  });

  readonly activeOverlayGeometries = computed<OverlayGeometry[]>(() => {
    const m = this.manifest();
    const inst = this.currentInstance();
    if (!m || !inst) return [];
    const list: OverlayGeometry[] = [];
    for (const grp of m.aiOverlays || []) {
      for (const ov of grp.overlays || []) {
        if (!ov.targetSopInstanceUid || ov.targetSopInstanceUid === inst.sopInstanceUid) {
          list.push(ov);
        }
      }
    }
    return list;
  });

  ngOnChanges(changes: SimpleChanges): void {
    if ((changes['studyId'] || changes['siteId']) && this.studyId && this.siteId) {
      this.loadManifest();
    }
  }

  ngOnDestroy(): void {
    this.clearBlobCache();
  }

  @HostListener('window:keydown', ['$event'])
  onKeyDown(evt: KeyboardEvent): void {
    if (!this.manifest()) return;
    const tag = (evt.target as HTMLElement)?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;
    if (evt.key === 'ArrowDown' || evt.key === 'ArrowRight') {
      evt.preventDefault();
      this.stepSlice(1);
    } else if (evt.key === 'ArrowUp' || evt.key === 'ArrowLeft') {
      evt.preventDefault();
      this.stepSlice(-1);
    }
  }

  private loadManifest(): void {
    this.clearBlobCache();
    this.loadingManifest.set(true);
    this.errorMessage.set('');
    this.manifest.set(null);
    this.selectedSeriesIndex.set(0);
    this.selectedSliceIndex.set(0);
    this.selectedFrame.set(0);
    this.activePreset.set('DEFAULT');
    this.customWindowActive.set(false);
    this.customWc.set(null);
    this.customWw.set(null);
    this.invert.set(false);
    this.resetTransform();

    this.http
      .get<ViewerStudyManifest>(`/api/v1/viewer/studies/${this.studyId}/manifest?siteId=${this.siteId}`)
      .subscribe({
        next: (m) => {
          this.manifest.set(m);
          this.loadingManifest.set(false);
          this.loadCurrentSlice();
        },
        error: (err) => {
          this.loadingManifest.set(false);
          this.errorMessage.set(err?.error?.message || 'Failed to load DICOM viewer manifest.');
        }
      });
  }

  selectSeries(idx: number): void {
    this.selectedSeriesIndex.set(idx);
    this.selectedSliceIndex.set(0);
    this.selectedFrame.set(0);
    this.loadCurrentSlice();
  }

  selectSlice(idx: number): void {
    const max = Math.max(0, (this.currentSeries()?.instances?.length || 1) - 1);
    const clamped = Math.max(0, Math.min(max, Number(idx) || 0));
    if (clamped !== this.selectedSliceIndex()) {
      this.selectedSliceIndex.set(clamped);
      this.selectedFrame.set(0);
      this.loadCurrentSlice();
    }
  }

  stepSlice(delta: number): void {
    this.selectSlice(this.selectedSliceIndex() + delta);
  }

  selectFrame(frameIdx: number): void {
    this.selectedFrame.set(Number(frameIdx) || 0);
    this.loadCurrentSlice();
  }

  selectPreset(code: string, wc: number | null, ww: number | null): void {
    this.activePreset.set(code);
    this.customWindowActive.set(false);
    this.customWc.set(wc);
    this.customWw.set(ww);
    this.loadCurrentSlice();
  }

  onCustomWindowChange(wc: number | null, ww: number | null): void {
    this.customWc.set(wc !== null && wc !== undefined && String(wc) !== '' ? Number(wc) : null);
    this.customWw.set(ww !== null && ww !== undefined && String(ww) !== '' ? Number(ww) : null);
    if (this.customWc() !== null && this.customWw() !== null && (this.customWw() as number) > 0) {
      this.customWindowActive.set(true);
      this.loadCurrentSlice();
    }
  }

  toggleInvert(): void {
    this.invert.set(!this.invert());
    this.loadCurrentSlice();
  }

  adjustZoom(delta: number): void {
    const next = Math.max(0.5, Math.min(4.0, Math.round((this.zoom() + delta) * 100) / 100));
    this.zoom.set(next);
  }

  resetTransform(): void {
    this.zoom.set(1);
    this.panX.set(0);
    this.panY.set(0);
  }

  onViewportWheel(evt: WheelEvent): void {
    evt.preventDefault();
    const count = this.currentSeries()?.instances?.length || 1;
    if (count > 1) {
      this.stepSlice(evt.deltaY > 0 ? 1 : -1);
    } else {
      this.adjustZoom(evt.deltaY > 0 ? -0.15 : 0.15);
    }
  }

  onPanStart(evt: MouseEvent): void {
    this.panning = true;
    this.panStartX = evt.clientX - this.panX();
    this.panStartY = evt.clientY - this.panY();
  }

  onPanMove(evt: MouseEvent): void {
    if (!this.panning) return;
    this.panX.set(evt.clientX - this.panStartX);
    this.panY.set(evt.clientY - this.panStartY);
  }

  onPanEnd(): void {
    this.panning = false;
  }

  focusOverlay(ov: OverlayGeometry): void {
    this.highlightedOverlayId.set(ov.id);
    this.showOverlays.set(true);
    if (ov.targetSopInstanceUid && this.manifest()) {
      const m = this.manifest()!;
      for (let sIdx = 0; sIdx < m.series.length; sIdx++) {
        const iIdx = m.series[sIdx].instances.findIndex((i) => i.sopInstanceUid === ov.targetSopInstanceUid);
        if (iIdx >= 0) {
          this.selectedSeriesIndex.set(sIdx);
          this.selectedSliceIndex.set(iIdx);
          this.loadCurrentSlice();
          break;
        }
      }
    }
  }

  private buildRenderUrl(instanceId: string, frame: number): string {
    const params = new URLSearchParams({
      siteId: this.siteId,
      preset: this.activePreset(),
      invert: String(this.invert()),
      frame: String(frame)
    });
    if (this.customWindowActive() && this.customWc() !== null && this.customWw() !== null) {
      params.set('wc', String(this.customWc()));
      params.set('ww', String(this.customWw()));
    }
    return `/api/v1/viewer/instances/${instanceId}/render?${params.toString()}`;
  }

  private loadCurrentSlice(): void {
    const inst = this.currentInstance();
    if (!inst) return;
    const url = this.buildRenderUrl(inst.instanceId, this.selectedFrame());
    const cached = this.blobCache.get(url);
    if (cached) {
      this.sliceImageUrl.set(cached);
      this.loadingSlice.set(false);
      this.prefetchNeighbors();
      return;
    }

    const reqToken = ++this.renderCounter;
    this.loadingSlice.set(true);
    this.http.get(url, { responseType: 'blob' }).subscribe({
      next: (blob) => {
        const objUrl = URL.createObjectURL(blob);
        this.putBlobCache(url, objUrl);
        if (reqToken === this.renderCounter) {
          this.sliceImageUrl.set(objUrl);
          this.loadingSlice.set(false);
        }
        this.prefetchNeighbors();
      },
      error: () => {
        if (reqToken === this.renderCounter) {
          this.loadingSlice.set(false);
        }
      }
    });
  }

  private prefetchNeighbors(): void {
    const instances = this.currentSeries()?.instances || [];
    const cur = this.selectedSliceIndex();
    for (const neighborIdx of [cur + 1, cur - 1]) {
      if (neighborIdx >= 0 && neighborIdx < instances.length) {
        const nUrl = this.buildRenderUrl(instances[neighborIdx].instanceId, 0);
        if (!this.blobCache.has(nUrl)) {
          this.http.get(nUrl, { responseType: 'blob' }).subscribe({
            next: (blob) => {
              if (!this.blobCache.has(nUrl)) {
                this.putBlobCache(nUrl, URL.createObjectURL(blob));
              }
            },
            error: () => {}
          });
        }
      }
    }
  }

  private putBlobCache(key: string, objUrl: string): void {
    if (this.blobCache.size >= 64) {
      const oldestKey = this.blobCache.keys().next().value;
      if (oldestKey) {
        const oldUrl = this.blobCache.get(oldestKey);
        if (oldUrl) URL.revokeObjectURL(oldUrl);
        this.blobCache.delete(oldestKey);
      }
    }
    this.blobCache.set(key, objUrl);
  }

  private clearBlobCache(): void {
    for (const url of this.blobCache.values()) {
      URL.revokeObjectURL(url);
    }
    this.blobCache.clear();
    this.sliceImageUrl.set('');
  }

  toPixelRect(ov: OverlayGeometry, cols: number, rows: number): { x: number; y: number; w: number; h: number } {
    if (ov.normalized) {
      return {
        x: Math.max(0, ov.x * cols),
        y: Math.max(0, ov.y * rows),
        w: Math.max(12, ov.width * cols),
        h: Math.max(12, ov.height * rows)
      };
    }
    return {
      x: Math.max(0, ov.x),
      y: Math.max(0, ov.y),
      w: Math.max(12, ov.width),
      h: Math.max(12, ov.height)
    };
  }

  severityColor(severity: string): string {
    const s = (severity || '').toUpperCase();
    if (s === 'CRITICAL' || s === 'SEVERE' || s === 'STAT' || s === 'HIGH') return '#e11d48';
    if (s === 'MODERATE' || s === 'ABNORMAL' || s === 'URGENT') return '#f59e0b';
    if (s === 'MILD') return '#0284c7';
    return '#10b981';
  }
}
