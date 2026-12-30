import { Component, EventEmitter, Input, Output, inject, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import { HttpClient } from '@angular/common/http';
import { StudyUploadResponse } from '../../app.models';

/**
 * Feature #4: Standalone HTTP Drag-and-Drop .dcm & .zip Study Uploader Modal.
 * Streams files into POST /api/v1/studies/upload which commits them verbatim into the
 * immutable Original DICOM Repository with SHA-256 checksums, deduplication, and optional auto-routing.
 */
@Component({
  selector: 'app-study-upload-modal',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="w-full max-w-2xl rounded-2xl border border-slate-200 bg-white shadow-2xl overflow-hidden flex flex-col max-h-[90vh]">
      <!-- Header -->
      <div class="px-6 py-4 bg-slate-900 text-white flex items-center justify-between gap-3">
        <div>
          <h3 class="text-sm font-extrabold flex items-center gap-2">
            <span>⬆ Upload DICOM Studies (.dcm / .zip)</span>
            <span class="rounded-full bg-emerald-500/20 border border-emerald-400/50 text-emerald-200 px-2 py-0.5 text-[10px] font-bold">
              Immutable SHA-256 Repo
            </span>
          </h3>
          <p class="text-[11px] text-slate-300 mt-0.5">
            Ingests single/multi-slice .dcm files or .zip study archives directly into the Original DICOM Repository with deduplication &amp; optional AI routing.
          </p>
        </div>
        <button (click)="closed.emit()" class="text-slate-300 hover:text-white font-bold px-2 py-1 text-sm">✕</button>
      </div>

      <!-- Body -->
      <div class="p-5 overflow-y-auto space-y-4 text-xs">
        <!-- Provenance & Routing Options -->
        <div class="grid grid-cols-1 sm:grid-cols-3 gap-3 rounded-xl border border-slate-200 bg-slate-50 p-3.5">
          <div>
            <label class="block text-[11px] font-bold text-slate-700 mb-1">Source Provenance</label>
            <select
              [(ngModel)]="sourceType"
              [disabled]="uploading()"
              class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-900">
              <option value="MODALITY">MODALITY (Direct Scanner / CD)</option>
              <option value="RIS_PACS">RIS_PACS (PACS Export)</option>
            </select>
          </div>
          <div>
            <label class="block text-[11px] font-bold text-slate-700 mb-1">Calling AE Title (Optional)</label>
            <input
              type="text"
              [(ngModel)]="callingAeTitle"
              [disabled]="uploading()"
              placeholder="HTTP_UPLOAD_MOD"
              class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono text-xs text-slate-900" />
          </div>
          <div class="flex items-end">
            <label class="flex items-center gap-2 cursor-pointer rounded-lg border border-slate-300 bg-white px-3 py-1.5 w-full">
              <input
                type="checkbox"
                [(ngModel)]="autoRoute"
                [disabled]="uploading()"
                class="h-4 w-4 rounded border-slate-300 text-emerald-600" />
              <span class="font-bold text-slate-800">Auto-validate &amp; Route</span>
            </label>
          </div>
        </div>

        <!-- Drag & Drop Zone -->
        <div
          (dragover)="onDragOver($event)"
          (dragleave)="onDragLeave($event)"
          (drop)="onDrop($event)"
          [class]="
            dragging()
              ? 'border-2 border-dashed border-emerald-500 bg-emerald-50/70'
              : 'border-2 border-dashed border-slate-300 bg-slate-50/80 hover:border-indigo-400 hover:bg-indigo-50/30'
          "
          class="rounded-2xl p-6 text-center transition cursor-pointer"
          (click)="fileInput.click()">
          <input
            #fileInput
            type="file"
            multiple
            accept=".dcm,.dicom,.zip,application/dicom,application/zip"
            class="hidden"
            (change)="onFilesSelected($event)" />
          <div class="text-2xl mb-1.5">🩻</div>
          <div class="font-extrabold text-slate-900 text-sm">
            Drop DICOM (.dcm) files or Study Archive (.zip) here
          </div>
          <div class="text-[11px] text-slate-500 mt-1">
            or click to browse · Zip-slip &amp; Zip-bomb protected · Up to 256 MB per file / 512 MB request
          </div>
        </div>

        <!-- Selected Files Queue -->
        @if (selectedFiles().length > 0) {
          <div class="rounded-xl border border-slate-200 overflow-hidden">
            <div class="bg-slate-100 px-3.5 py-2 flex items-center justify-between font-bold text-slate-700">
              <span>Selected Files ({{ selectedFiles().length }} · {{ formatBytes(totalSelectedBytes()) }})</span>
              <button
                type="button"
                (click)="clearFiles()"
                [disabled]="uploading()"
                class="text-rose-600 hover:text-rose-800 text-[11px] font-bold disabled:opacity-50">
                Clear All
              </button>
            </div>
            <div class="max-h-40 overflow-y-auto divide-y divide-slate-100 bg-white">
              @for (f of selectedFiles(); track $index) {
                <div class="px-3.5 py-2 flex items-center justify-between gap-2">
                  <div class="flex items-center gap-2 min-w-0">
                    <span class="rounded bg-indigo-50 border border-indigo-200 text-indigo-800 px-1.5 py-0.5 font-mono text-[10px] font-bold shrink-0">
                      {{ f.name.toLowerCase().endsWith('.zip') ? 'ZIP' : 'DCM' }}
                    </span>
                    <span class="font-mono text-slate-900 truncate">{{ f.name }}</span>
                  </div>
                  <div class="flex items-center gap-2 shrink-0">
                    <span class="text-slate-500 font-mono text-[11px]">{{ formatBytes(f.size) }}</span>
                    <button
                      type="button"
                      (click)="removeFile($index)"
                      [disabled]="uploading()"
                      class="text-slate-400 hover:text-rose-600 font-bold px-1">
                      ✕
                    </button>
                  </div>
                </div>
              }
            </div>
          </div>
        }

        <!-- Error Banner -->
        @if (errorMessage()) {
          <div class="rounded-xl border border-rose-300 bg-rose-50 px-4 py-3 text-rose-900 font-semibold">
            ✕ {{ errorMessage() }}
          </div>
        }

        <!-- Upload Outcome Report -->
        @if (result(); as res) {
          <div class="rounded-2xl border-2 border-emerald-300 bg-emerald-50/70 p-4 space-y-3">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div class="font-extrabold text-emerald-950 text-xs">✓ {{ res.message }}</div>
              @if (res.studyIds && res.studyIds.length > 0) {
                <button
                  type="button"
                  (click)="openStudyInViewer.emit(res.studyIds[0])"
                  class="rounded-xl bg-indigo-600 hover:bg-indigo-700 text-white px-3 py-1.5 text-[11px] font-bold shadow-sm whitespace-nowrap">
                  🩻 Open Study in Multi-Slice Viewer
                </button>
              }
            </div>
            <div class="grid grid-cols-2 sm:grid-cols-4 gap-2 text-center">
              <div class="rounded-xl bg-white border border-emerald-200 p-2">
                <div class="text-[10px] font-bold uppercase text-slate-500">Stored</div>
                <div class="text-lg font-extrabold text-emerald-700">{{ res.storedInstances }}</div>
              </div>
              <div class="rounded-xl bg-white border border-slate-200 p-2">
                <div class="text-[10px] font-bold uppercase text-slate-500">Duplicates</div>
                <div class="text-lg font-extrabold text-slate-700">{{ res.duplicateInstances }}</div>
              </div>
              <div class="rounded-xl bg-white border border-indigo-200 p-2">
                <div class="text-[10px] font-bold uppercase text-slate-500">AI Jobs</div>
                <div class="text-lg font-extrabold text-indigo-700">{{ res.jobsCreated }}</div>
              </div>
              <div class="rounded-xl bg-white border border-rose-200 p-2">
                <div class="text-[10px] font-bold uppercase text-slate-500">Errors</div>
                <div class="text-lg font-extrabold" [class]="res.failedFilesCount > 0 ? 'text-rose-700' : 'text-slate-400'">
                  {{ res.failedFilesCount }}
                </div>
              </div>
            </div>

            @if (res.errors && res.errors.length > 0) {
              <div class="rounded-xl border border-amber-300 bg-amber-50 p-3 space-y-1 max-h-32 overflow-y-auto">
                <div class="font-bold text-amber-950 text-[11px]">Skipped / Rejected Files:</div>
                @for (e of res.errors; track $index) {
                  <div class="font-mono text-[10.5px] text-amber-900">
                    <strong>{{ e.fileName }}:</strong> {{ e.reason }}
                  </div>
                }
              </div>
            }
          </div>
        }
      </div>

      <!-- Footer -->
      <div class="px-6 py-3.5 bg-slate-50 border-t border-slate-200 flex items-center justify-between gap-3">
        <span class="text-[11px] text-slate-500">
          Site tenant: <code class="font-mono text-slate-700">{{ siteId }}</code>
        </span>
        <div class="flex items-center gap-2">
          <button
            type="button"
            (click)="closed.emit()"
            class="rounded-xl border border-slate-300 bg-white hover:bg-slate-100 px-4 py-2 text-xs font-bold text-slate-700">
            Close
          </button>
          <button
            type="button"
            (click)="startUpload()"
            [disabled]="uploading() || selectedFiles().length === 0"
            class="rounded-xl bg-emerald-600 hover:bg-emerald-700 disabled:opacity-50 px-4 py-2 text-xs font-bold text-white shadow-sm">
            {{ uploading() ? '⏳ Ingesting & Verifying SHA-256...' : '⬆ Upload & Ingest Study' }}
          </button>
        </div>
      </div>
    </div>
  `
})
export class StudyUploadModalComponent {
  private readonly http = inject(HttpClient);

  @Input({ required: true }) siteId!: string;
  @Output() closed = new EventEmitter<void>();
  @Output() uploadCompleted = new EventEmitter<StudyUploadResponse>();
  @Output() openStudyInViewer = new EventEmitter<string>();

  sourceType: 'MODALITY' | 'RIS_PACS' = 'MODALITY';
  callingAeTitle = '';
  autoRoute = true;

  readonly dragging = signal<boolean>(false);
  readonly uploading = signal<boolean>(false);
  readonly selectedFiles = signal<File[]>([]);
  readonly errorMessage = signal<string>('');
  readonly result = signal<StudyUploadResponse | null>(null);

  onDragOver(evt: DragEvent): void {
    evt.preventDefault();
    evt.stopPropagation();
    this.dragging.set(true);
  }

  onDragLeave(evt: DragEvent): void {
    evt.preventDefault();
    evt.stopPropagation();
    this.dragging.set(false);
  }

  onDrop(evt: DragEvent): void {
    evt.preventDefault();
    evt.stopPropagation();
    this.dragging.set(false);
    const list = evt.dataTransfer?.files;
    if (list && list.length > 0) {
      this.appendFiles(Array.from(list));
    }
  }

  onFilesSelected(evt: Event): void {
    const input = evt.target as HTMLInputElement;
    if (input.files && input.files.length > 0) {
      this.appendFiles(Array.from(input.files));
      input.value = '';
    }
  }

  private appendFiles(incoming: File[]): void {
    this.errorMessage.set('');
    this.selectedFiles.update((prev) => [...prev, ...incoming]);
  }

  removeFile(index: number): void {
    this.selectedFiles.update((prev) => prev.filter((_, i) => i !== index));
  }

  clearFiles(): void {
    this.selectedFiles.set([]);
    this.result.set(null);
    this.errorMessage.set('');
  }

  totalSelectedBytes(): number {
    return this.selectedFiles().reduce((acc, f) => acc + f.size, 0);
  }

  startUpload(): void {
    const files = this.selectedFiles();
    if (files.length === 0 || this.uploading()) return;

    this.uploading.set(true);
    this.errorMessage.set('');
    this.result.set(null);

    const formData = new FormData();
    for (const f of files) {
      formData.append('files', f, f.name);
    }

    const params = new URLSearchParams({
      siteId: this.siteId,
      sourceType: this.sourceType,
      autoRoute: String(this.autoRoute)
    });
    if (this.callingAeTitle.trim()) {
      params.set('callingAeTitle', this.callingAeTitle.trim());
    }

    this.http.post<StudyUploadResponse>(`/api/v1/studies/upload?${params.toString()}`, formData).subscribe({
      next: (res) => {
        this.uploading.set(false);
        this.result.set(res);
        this.selectedFiles.set([]);
        this.uploadCompleted.emit(res);
      },
      error: (err) => {
        this.uploading.set(false);
        const msg =
          err?.error?.message ||
          err?.error?.detail ||
          (err?.status === 403
            ? 'Your role is not authorized to upload DICOM studies.'
            : 'Upload failed. Check file validity and server logs.');
        this.errorMessage.set(msg);
      }
    });
  }

  formatBytes(bytes: number): string {
    if (!bytes) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB'];
    let v = bytes;
    let idx = 0;
    while (v >= 1024 && idx < units.length - 1) {
      v /= 1024;
      idx++;
    }
    return `${v.toFixed(v >= 10 || idx === 0 ? 0 : 1)} ${units[idx]}`;
  }
}
