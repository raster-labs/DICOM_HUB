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
import { MarketplaceInstallOutcome, MarketplaceTemplateView } from '../../app.models';
import { CommandCentreApiService } from '../../core/state/command-centre-api.service';

/**
 * Feature #5: Self-Service AI Vendor Marketplace & Atomic Shadow-Mode Installer.
 * Provisions VendorConfig (strictly starting in SHADOW MODE), PS3.15 De-ID link,
 * RoutingRule, and independent Working-Copy CleanupPolicy in one transaction.
 */
@Component({
  selector: 'app-marketplace',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="space-y-5 text-xs">
      <!-- Header Banner -->
      <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm flex flex-wrap items-center justify-between gap-4">
        <div class="space-y-1">
          <div class="flex items-center gap-2.5">
            <h1 class="text-base font-extrabold text-slate-900">
              🛒 Self-Service AI Vendor Marketplace
            </h1>
            <span class="rounded-full bg-indigo-50 border border-indigo-200 text-indigo-800 px-2.5 py-0.5 text-[10.5px] font-extrabold">
              {{ templates().length }} Validated Blueprints
            </span>
            <span class="rounded-full bg-amber-50 border border-amber-300 text-amber-900 px-2.5 py-0.5 text-[10.5px] font-extrabold">
              🛡 Safe Shadow-Mode Default
            </span>
          </div>
          <p class="text-xs text-slate-500 max-w-3xl">
            Install pre-configured clinical AI connectors in one click. Every installation atomically creates a site-scoped
            <strong class="text-slate-700">Shadow Mode</strong> vendor connector, linked PS3.15 de-identification profile,
            modality routing rule, and isolated working-copy cleanup policy without affecting clinical PACS return until validated.
          </p>
        </div>

        <div class="flex items-center gap-2">
          <button
            type="button"
            (click)="loadTemplates()"
            [disabled]="loading()"
            class="rounded-xl bg-slate-900 hover:bg-slate-800 disabled:opacity-50 text-white px-3.5 py-2 font-bold">
            {{ loading() ? 'Loading…' : '↻ Refresh Catalog' }}
          </button>
        </div>
      </div>

      <!-- Latest Install Receipt Banner -->
      @if (lastInstall(); as outcome) {
        <div class="rounded-2xl border border-emerald-300 bg-emerald-50/80 p-4 flex flex-wrap items-center justify-between gap-3 shadow-sm">
          <div class="space-y-0.5">
            <div class="text-xs font-extrabold text-emerald-950">
              ✓ Installed {{ outcome.templateCode }} → Vendor Code <code class="font-mono bg-white px-1.5 py-0.5 rounded border border-emerald-200">{{ outcome.vendorCode }}</code>
            </div>
            <div class="text-[11px] text-emerald-900">{{ outcome.message }}</div>
          </div>
          <div class="flex items-center gap-2">
            <span class="rounded-full bg-amber-100 border border-amber-300 text-amber-900 px-2.5 py-1 text-[10px] font-extrabold">
              SHADOW MODE: {{ outcome.shadowMode ? 'ACTIVE' : 'OFF' }}
            </span>
            <button
              type="button"
              (click)="lastInstall.set(null)"
              class="rounded-lg border border-emerald-300 bg-white px-2 py-1 text-[10px] font-bold text-emerald-900 hover:bg-emerald-100">
              Dismiss
            </button>
          </div>
        </div>
      }

      <!-- Search & Modality Filter Bar -->
      <div class="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm flex flex-wrap items-center justify-between gap-3">
        <div class="flex flex-wrap items-center gap-1.5">
          @for (mod of modalityFilters; track mod) {
            <button
              type="button"
              (click)="selectedModality.set(mod)"
              class="rounded-xl px-3 py-1.5 font-bold transition border"
              [class]="selectedModality() === mod
                ? 'bg-emerald-600 text-white border-emerald-600 shadow-sm'
                : 'bg-slate-50 text-slate-700 border-slate-200 hover:bg-slate-100'">
              {{ mod === 'ALL' ? 'All Modalities (' + templates().length + ')' : mod }}
            </button>
          }
        </div>

        <input
          type="text"
          [ngModel]="searchQuery()"
          (ngModelChange)="searchQuery.set($event)"
          placeholder="Search vendor, use case, regulatory badge, or protocol..."
          class="w-full sm:w-80 rounded-xl border border-slate-300 bg-slate-50 focus:bg-white px-3 py-1.5 text-xs focus:border-emerald-600 focus:outline-none" />
      </div>

      <!-- Blueprint Cards Grid -->
      @if (loading() && templates().length === 0) {
        <div class="rounded-2xl border border-slate-200 bg-white p-10 text-center text-slate-500">
          Loading validated AI vendor blueprints…
        </div>
      } @else if (filteredTemplates().length === 0) {
        <div class="rounded-2xl border border-slate-200 bg-white p-10 text-center text-slate-500">
          No marketplace blueprints match the current filter.
        </div>
      } @else {
        <div class="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4">
          @for (tpl of filteredTemplates(); track tpl.templateCode) {
            <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm flex flex-col justify-between gap-4 hover:border-emerald-300 transition">
              <div class="space-y-3">
                <!-- Badges Row -->
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span class="rounded-lg bg-slate-900 text-white px-2 py-0.5 font-mono text-[10px] font-bold">
                      {{ tpl.modality }}
                    </span>
                    <span class="rounded-lg bg-indigo-50 border border-indigo-200 text-indigo-800 px-2 py-0.5 text-[10px] font-bold">
                      {{ tpl.regulatoryBadge }}
                    </span>
                    @if (tpl.installedInSite) {
                      <span class="rounded-lg bg-emerald-100 border border-emerald-300 text-emerald-900 px-2 py-0.5 text-[10px] font-extrabold">
                        ✓ Installed in Site
                      </span>
                    }
                  </div>
                  <span class="font-mono text-[10px] text-slate-500">SLA {{ tpl.slaMinutes }}m</span>
                </div>

                <!-- Title & Description -->
                <div>
                  <div class="text-sm font-extrabold text-slate-900">{{ tpl.vendorName }}</div>
                  <div class="text-[11px] font-semibold text-emerald-700">{{ tpl.useCaseName }}</div>
                  <p class="mt-1.5 text-[11px] text-slate-600 leading-relaxed">{{ tpl.description }}</p>
                </div>

                <!-- Protocol Specs -->
                <div class="rounded-xl bg-slate-50 border border-slate-200 p-2.5 grid grid-cols-2 gap-x-3 gap-y-1.5 text-[10.5px]">
                  <div>
                    <span class="text-slate-400 block">Template Code</span>
                    <span class="font-mono font-bold text-slate-800">{{ tpl.templateCode }}</span>
                  </div>
                  <div>
                    <span class="text-slate-400 block">Transport</span>
                    <span class="font-mono font-bold text-slate-800">{{ tpl.connectorType }}</span>
                  </div>
                  <div>
                    <span class="text-slate-400 block">Outbound Format</span>
                    <span class="font-mono text-slate-700 truncate block" [title]="tpl.outboundImageFormat">{{ tpl.outboundImageFormat }}</span>
                  </div>
                  <div>
                    <span class="text-slate-400 block">Return Delivery</span>
                    <span class="font-mono text-slate-700 truncate block" [title]="tpl.returnDeliveryMode">{{ tpl.returnDeliveryMode }}</span>
                  </div>
                  <div class="col-span-2">
                    <span class="text-slate-400 block">Study Pattern &amp; Body Part</span>
                    <span class="font-mono text-slate-700">{{ tpl.bodyPart }} · {{ tpl.studyDescriptionPattern }}</span>
                  </div>
                </div>

                <!-- Optional Custom Endpoint / API Key Drawer -->
                @if (configuringCode() === tpl.templateCode) {
                  <div class="rounded-xl border border-indigo-200 bg-indigo-50/50 p-3 space-y-2">
                    <div class="font-bold text-indigo-950 text-[11px]">Optional Endpoint &amp; Secret Overrides</div>
                    <div>
                      <label class="block text-[10px] font-bold text-slate-600 mb-0.5">API Base URL (optional)</label>
                      <input
                        type="text"
                        [(ngModel)]="overrideApiUrl"
                        [placeholder]="tpl.defaultApiUrl"
                        class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono text-[11px]" />
                    </div>
                    <div>
                      <label class="block text-[10px] font-bold text-slate-600 mb-0.5">API Key / Bearer Secret (AES-256 encrypted)</label>
                      <input
                        type="password"
                        [(ngModel)]="overrideApiKey"
                        placeholder="Leave blank for Shadow/Mock mode"
                        class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono text-[11px]" />
                    </div>
                    <label class="flex items-center gap-2 text-[11px] font-semibold text-slate-700 cursor-pointer">
                      <input type="checkbox" [(ngModel)]="createRoutingRule" class="rounded border-slate-300" />
                      Auto-create site-scoped Shadow Routing Rule
                    </label>
                  </div>
                }
              </div>

              <!-- Action Buttons -->
              <div class="pt-3 border-t border-slate-100 flex items-center justify-between gap-2">
                <button
                  type="button"
                  (click)="toggleConfig(tpl.templateCode)"
                  class="rounded-xl border border-slate-300 bg-white hover:bg-slate-50 px-3 py-2 text-[11px] font-bold text-slate-700">
                  {{ configuringCode() === tpl.templateCode ? 'Hide Overrides' : '⚙ Custom Endpoint' }}
                </button>
                <button
                  type="button"
                  (click)="install(tpl)"
                  [disabled]="installingCode() === tpl.templateCode"
                  class="flex-1 rounded-xl bg-emerald-600 hover:bg-emerald-700 disabled:opacity-50 text-white px-3.5 py-2 text-[11px] font-extrabold shadow-sm transition">
                  @if (installingCode() === tpl.templateCode) {
                    Installing…
                  } @else if (tpl.installedInSite) {
                    ⚡ Install Another Instance (Shadow)
                  } @else {
                    ⚡ Install in Shadow Mode
                  }
                </button>
              </div>
            </div>
          }
        </div>
      }
    </div>
  `
})
export class MarketplaceComponent implements OnChanges {
  private readonly api = inject(CommandCentreApiService);

  @Input({ required: true }) siteId = '';
  @Output() installed = new EventEmitter<MarketplaceInstallOutcome>();
  @Output() toast = new EventEmitter<{
    type: 'success' | 'error' | 'warning' | 'info';
    title: string;
    message: string;
  }>();

  readonly templates = signal<MarketplaceTemplateView[]>([]);
  readonly loading = signal<boolean>(false);
  readonly installingCode = signal<string | null>(null);
  readonly configuringCode = signal<string | null>(null);
  readonly selectedModality = signal<string>('ALL');
  readonly searchQuery = signal<string>('');
  readonly lastInstall = signal<MarketplaceInstallOutcome | null>(null);

  readonly modalityFilters = ['ALL', 'CR', 'CT', 'MR', 'MG'];

  overrideApiUrl = '';
  overrideApiKey = '';
  createRoutingRule = true;

  readonly filteredTemplates = computed(() => {
    const mod = this.selectedModality();
    const q = this.searchQuery().trim().toLowerCase();
    return this.templates().filter((t) => {
      if (mod !== 'ALL' && !t.modality.toUpperCase().includes(mod)) {
        return false;
      }
      if (!q) return true;
      return (
        t.vendorName.toLowerCase().includes(q) ||
        t.useCaseName.toLowerCase().includes(q) ||
        t.templateCode.toLowerCase().includes(q) ||
        t.regulatoryBadge.toLowerCase().includes(q) ||
        t.connectorType.toLowerCase().includes(q) ||
        t.description.toLowerCase().includes(q)
      );
    });
  });

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['siteId'] && this.siteId) {
      this.loadTemplates();
    }
  }

  loadTemplates(): void {
    if (!this.siteId) return;
    this.loading.set(true);
    this.api.listMarketplaceTemplates(this.siteId).subscribe({
      next: (list) => {
        this.templates.set(list);
        this.loading.set(false);
      },
      error: (err) => {
        this.loading.set(false);
        this.toast.emit({
          type: 'error',
          title: 'Marketplace Load Failed',
          message: err?.error?.message || err?.message || 'Unable to load AI vendor catalog.'
        });
      }
    });
  }

  toggleConfig(code: string): void {
    if (this.configuringCode() === code) {
      this.configuringCode.set(null);
    } else {
      this.configuringCode.set(code);
      this.overrideApiUrl = '';
      this.overrideApiKey = '';
      this.createRoutingRule = true;
    }
  }

  install(tpl: MarketplaceTemplateView): void {
    if (!this.siteId) return;
    this.installingCode.set(tpl.templateCode);
    const useOverrides = this.configuringCode() === tpl.templateCode;
    this.api
      .installMarketplaceTemplate(this.siteId, tpl.templateCode, {
        apiBaseUrl: useOverrides && this.overrideApiUrl.trim() ? this.overrideApiUrl.trim() : undefined,
        apiKey: useOverrides && this.overrideApiKey.trim() ? this.overrideApiKey.trim() : undefined,
        createRoutingRule: useOverrides ? this.createRoutingRule : true
      })
      .subscribe({
        next: (outcome) => {
          this.installingCode.set(null);
          this.configuringCode.set(null);
          this.lastInstall.set(outcome);
          this.toast.emit({
            type: 'success',
            title: 'Marketplace Vendor Installed (Shadow Mode)',
            message: outcome.message
          });
          this.installed.emit(outcome);
          this.loadTemplates();
        },
        error: (err) => {
          this.installingCode.set(null);
          this.toast.emit({
            type: 'error',
            title: 'Marketplace Install Failed',
            message: err?.error?.message || err?.message || 'Check DICOM Config CREATE permissions.'
          });
        }
      });
  }
}
