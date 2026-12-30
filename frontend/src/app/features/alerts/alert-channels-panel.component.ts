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
import { HttpClient } from '@angular/common/http';
import { AlertDeliveryLog, AlertNotificationChannel } from '../../app.models';

/**
 * Feature #13: External Alert Notification Channels Manager (Webhook / Slack / MS Teams / SMTP)
 * with live "Send Test Alert" verification and Delivery Logs audit table.
 */
@Component({
  selector: 'app-alert-channels-panel',
  standalone: true,
  imports: [CommonModule, FormsModule],
  template: `
    <div class="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm space-y-4 text-xs">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-sm font-extrabold text-slate-900">
            🔔 External Alert Notification Channels (Webhook / Slack / MS Teams / Email SMTP)
          </h2>
          <p class="text-[11px] text-slate-500">
            Dispatch privacy-safe notifications on STAT findings, SLA breaches, FR-14 de-identification blocks, and dead-letter job failures.
          </p>
        </div>
        <button
          type="button"
          (click)="loadAll()"
          class="rounded-xl bg-slate-900 hover:bg-slate-800 text-white px-3 py-1.5 font-bold">
          ↻ Refresh Channels
        </button>
      </div>

      <!-- Create Channel Form -->
      <div class="rounded-xl border border-indigo-200 bg-indigo-50/40 p-3.5 space-y-3">
        <div class="font-extrabold text-indigo-950">+ Add Alert Channel</div>
        <div class="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-2.5">
          <div>
            <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Channel Name</label>
            <input
              type="text"
              [(ngModel)]="form.channelName"
              placeholder="e.g. Radiology STAT Slack"
              class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5" />
          </div>
          <div>
            <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Protocol</label>
            <select [(ngModel)]="form.channelType" class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-semibold">
              <option value="WEBHOOK">WEBHOOK (JSON + HMAC-SHA256)</option>
              <option value="SLACK">SLACK (Block Kit Webhook)</option>
              <option value="TEAMS">MS TEAMS (Adaptive Card)</option>
              <option value="EMAIL_SMTP">EMAIL_SMTP (On-Prem Mail Relay)</option>
            </select>
          </div>
          @if (form.channelType !== 'EMAIL_SMTP') {
            <div class="lg:col-span-2">
              <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Webhook / Target Endpoint URL</label>
              <input
                type="text"
                [(ngModel)]="form.targetEndpoint"
                placeholder="https://hooks.slack.com/services/... or http://127.0.0.1:..."
                class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono" />
            </div>
          } @else {
            <div>
              <label class="block text-[10.5px] font-bold text-slate-700 mb-1">SMTP Host : Port</label>
              <div class="flex gap-1.5">
                <input
                  type="text"
                  [(ngModel)]="form.smtpHost"
                  placeholder="smtp.hospital.local"
                  class="flex-1 rounded-lg border border-slate-300 bg-white px-2 py-1.5 font-mono" />
                <input
                  type="number"
                  [(ngModel)]="form.smtpPort"
                  class="w-16 rounded-lg border border-slate-300 bg-white px-2 py-1.5 font-mono" />
              </div>
            </div>
            <div>
              <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Recipients (comma-separated)</label>
              <input
                type="text"
                [(ngModel)]="form.recipients"
                placeholder="oncall@kauveryhospital.com"
                class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono" />
            </div>
          }
        </div>

        <div class="grid grid-cols-1 sm:grid-cols-3 gap-2.5 items-end">
          <div>
            <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Auth Secret / SMTP Password (Optional, AES-256 Encrypted)</label>
            <input
              type="password"
              [(ngModel)]="form.authSecret"
              placeholder="Optional Bearer / HMAC secret"
              class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono" />
          </div>
          <div>
            <label class="block text-[10.5px] font-bold text-slate-700 mb-1">Trigger Events (CSV)</label>
            <input
              type="text"
              [(ngModel)]="form.triggerEvents"
              class="w-full rounded-lg border border-slate-300 bg-white px-2.5 py-1.5 font-mono" />
          </div>
          <div>
            <button
              type="button"
              (click)="createChannel()"
              [disabled]="!form.channelName.trim() || saving()"
              class="w-full rounded-xl bg-emerald-600 hover:bg-emerald-700 disabled:opacity-50 text-white py-2 font-bold">
              {{ saving() ? 'Saving...' : '+ Register Alert Channel' }}
            </button>
          </div>
        </div>
      </div>

      <!-- Configured Channels Table -->
      <div class="overflow-x-auto rounded-xl border border-slate-200">
        <table class="w-full text-left text-xs">
          <thead class="bg-slate-50 border-b border-slate-200 text-slate-600 uppercase text-[10.5px]">
            <tr>
              <th class="px-3 py-2">Channel</th>
              <th class="px-3 py-2">Target</th>
              <th class="px-3 py-2">Trigger Events</th>
              <th class="px-3 py-2">Status</th>
              <th class="px-3 py-2">Actions</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-slate-200">
            @for (ch of channels(); track ch.id) {
              <tr class="hover:bg-slate-50">
                <td class="px-3 py-2">
                  <div class="font-bold text-slate-900">{{ ch.channelName }}</div>
                  <span class="rounded bg-indigo-50 border border-indigo-200 text-indigo-800 px-1.5 py-0.5 font-mono text-[10px] font-bold">
                    {{ ch.channelType }}
                  </span>
                </td>
                <td class="px-3 py-2 font-mono text-[11px] text-slate-700 max-w-[260px] truncate">
                  {{ ch.channelType === 'EMAIL_SMTP' ? (ch.smtpHost + ':' + ch.smtpPort + ' → ' + ch.recipients) : ch.targetEndpoint }}
                </td>
                <td class="px-3 py-2 font-mono text-[10.5px] text-slate-600 max-w-[240px] truncate">{{ ch.triggerEvents }}</td>
                <td class="px-3 py-2">
                  <span [class]="ch.active ? 'text-emerald-700 font-bold' : 'text-slate-400 font-bold'">
                    {{ ch.active ? 'ACTIVE' : 'PAUSED' }}
                  </span>
                </td>
                <td class="px-3 py-2">
                  <div class="flex items-center gap-1.5">
                    <button
                      type="button"
                      (click)="sendTest(ch)"
                      [disabled]="testingId() === ch.id"
                      class="rounded-lg bg-indigo-600 hover:bg-indigo-700 disabled:opacity-50 text-white px-2.5 py-1 text-[11px] font-bold whitespace-nowrap">
                      {{ testingId() === ch.id ? 'Sending...' : '🔔 Send Test Alert' }}
                    </button>
                    <button
                      type="button"
                      (click)="toggleActive(ch)"
                      class="rounded-lg bg-slate-100 hover:bg-slate-200 border border-slate-300 px-2 py-1 text-[11px] font-semibold">
                      {{ ch.active ? 'Pause' : 'Enable' }}
                    </button>
                    <button
                      type="button"
                      (click)="deleteChannel(ch)"
                      class="rounded-lg bg-rose-50 hover:bg-rose-100 border border-rose-300 text-rose-700 px-2 py-1 text-[11px] font-semibold">
                      Delete
                    </button>
                  </div>
                </td>
              </tr>
            } @empty {
              <tr>
                <td colspan="5" class="px-4 py-5 text-center text-slate-500">
                  No external alert channels configured yet. Register a Webhook, Slack, Teams, or SMTP relay above.
                </td>
              </tr>
            }
          </tbody>
        </table>
      </div>

      <!-- Recent Alert Delivery Logs -->
      @if (deliveryLogs().length > 0) {
        <div class="space-y-1.5">
          <div class="font-extrabold text-slate-800">Recent Alert Delivery Audit Logs ({{ deliveryLogs().length }})</div>
          <div class="max-h-48 overflow-y-auto rounded-xl border border-slate-200">
            <table class="w-full text-left text-[11px]">
              <thead class="bg-slate-50 border-b border-slate-200 text-slate-600 uppercase text-[10px]">
                <tr>
                  <th class="px-3 py-1.5">Time</th>
                  <th class="px-3 py-1.5">Event</th>
                  <th class="px-3 py-1.5">Outcome</th>
                  <th class="px-3 py-1.5">Summary</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-slate-100">
                @for (l of deliveryLogs(); track l.id) {
                  <tr>
                    <td class="px-3 py-1.5 font-mono text-slate-500 whitespace-nowrap">{{ l.sentAt | date:'shortTime' }}</td>
                    <td class="px-3 py-1.5 font-mono font-bold text-slate-800 whitespace-nowrap">{{ l.eventType }}</td>
                    <td class="px-3 py-1.5 whitespace-nowrap">
                      <span
                        class="rounded-full px-2 py-0.5 text-[10px] font-extrabold"
                        [class]="l.outcome === 'DELIVERED' ? 'bg-emerald-100 text-emerald-800' : 'bg-rose-100 text-rose-800'">
                        {{ l.outcome }}{{ l.httpStatus ? ' (' + l.httpStatus + ')' : '' }}
                      </span>
                    </td>
                    <td class="px-3 py-1.5 text-slate-600 truncate max-w-[420px]">
                      {{ l.payloadSummary }}{{ l.errorMessage ? ' — ' + l.errorMessage : '' }}
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        </div>
      }
    </div>
  `
})
export class AlertChannelsPanelComponent implements OnChanges {
  private readonly http = inject(HttpClient);

  @Input({ required: true }) siteId!: string;
  @Output() toast = new EventEmitter<{ type: 'success' | 'error' | 'warning' | 'info'; title: string; message: string }>();

  readonly channels = signal<AlertNotificationChannel[]>([]);
  readonly deliveryLogs = signal<AlertDeliveryLog[]>([]);
  readonly saving = signal<boolean>(false);
  readonly testingId = signal<string | null>(null);

  form = {
    channelName: '',
    channelType: 'WEBHOOK',
    targetEndpoint: '',
    authSecret: '',
    smtpHost: '',
    smtpPort: 587,
    smtpFrom: 'dicomhub@kauveryhospital.local',
    recipients: '',
    triggerEvents: 'STAT_FINDING_DETECTED,SLA_BREACHED,DEIDENTIFICATION_FAILED,JOB_FAILED'
  };

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['siteId'] && this.siteId) {
      this.loadAll();
    }
  }

  loadAll(): void {
    this.http.get<AlertNotificationChannel[]>(`/api/v1/alerts/channels?siteId=${this.siteId}`).subscribe({
      next: (list) => this.channels.set(list || []),
      error: () => {}
    });
    this.http.get<AlertDeliveryLog[]>(`/api/v1/alerts/delivery-logs?siteId=${this.siteId}`).subscribe({
      next: (list) => this.deliveryLogs.set(list || []),
      error: () => {}
    });
  }

  createChannel(): void {
    if (!this.form.channelName.trim() || this.saving()) return;
    this.saving.set(true);
    this.http
      .post<AlertNotificationChannel>(`/api/v1/alerts/channels?siteId=${this.siteId}`, {
        ...this.form,
        active: true
      })
      .subscribe({
        next: (created) => {
          this.saving.set(false);
          this.form.channelName = '';
          this.form.targetEndpoint = '';
          this.form.authSecret = '';
          this.toast.emit({
            type: 'success',
            title: 'Alert Channel Registered',
            message: `${created.channelName} (${created.channelType}) is now active.`
          });
          this.loadAll();
        },
        error: (err) => {
          this.saving.set(false);
          this.toast.emit({
            type: 'error',
            title: 'Channel Creation Failed',
            message: err?.error?.message || 'Unable to save alert channel.'
          });
        }
      });
  }

  sendTest(ch: AlertNotificationChannel): void {
    this.testingId.set(ch.id);
    this.http.post<AlertDeliveryLog>(`/api/v1/alerts/channels/${ch.id}/test?siteId=${this.siteId}`, {}).subscribe({
      next: (logRow) => {
        this.testingId.set(null);
        this.toast.emit({
          type: logRow.outcome === 'DELIVERED' ? 'success' : 'warning',
          title: `Test Alert ${logRow.outcome}`,
          message: logRow.errorMessage || `Delivered to ${ch.channelName} (status ${logRow.httpStatus || 200}).`
        });
        this.loadAll();
      },
      error: (err) => {
        this.testingId.set(null);
        this.toast.emit({
          type: 'error',
          title: 'Test Alert Failed',
          message: err?.error?.message || 'Request failed.'
        });
      }
    });
  }

  toggleActive(ch: AlertNotificationChannel): void {
    this.http
      .put<AlertNotificationChannel>(`/api/v1/alerts/channels/${ch.id}?siteId=${this.siteId}`, {
        active: !ch.active
      })
      .subscribe({
        next: () => this.loadAll(),
        error: () => {}
      });
  }

  deleteChannel(ch: AlertNotificationChannel): void {
    this.http.delete(`/api/v1/alerts/channels/${ch.id}?siteId=${this.siteId}`).subscribe({
      next: () => {
        this.toast.emit({ type: 'info', title: 'Channel Deleted', message: `Removed ${ch.channelName}.` });
        this.loadAll();
      },
      error: () => {}
    });
  }
}
