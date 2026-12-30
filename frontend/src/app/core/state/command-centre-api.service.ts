import { Injectable, inject } from '@angular/core';
import { HttpClient, HttpResponse } from '@angular/common/http';
import { Observable } from 'rxjs';
import {
  AnalyticsOverview,
  DiskQuotaStatus,
  DpdpErasureRequest,
  HashChainVerification,
  MarketplaceInstallOutcome,
  MarketplaceTemplateView,
  StorageCommitmentRecord
} from '../../app.models';

/**
 * Feature #16 Modular Strangler API Facade:
 * Centralizes site-scoped typed HTTP operations for Marketplace, Drift/SLA Analytics,
 * and Compliance Governance so feature components remain decoupled from AppComponent.
 */
@Injectable({ providedIn: 'root' })
export class CommandCentreApiService {
  private readonly http = inject(HttpClient);
  private readonly apiBase = '/api/v1';

  // --- Feature #5: AI Vendor Marketplace ---
  listMarketplaceTemplates(siteId: string): Observable<MarketplaceTemplateView[]> {
    return this.http.get<MarketplaceTemplateView[]>(
      `${this.apiBase}/marketplace/templates?siteId=${encodeURIComponent(siteId)}`
    );
  }

  installMarketplaceTemplate(
    siteId: string,
    templateCode: string,
    payload: { apiBaseUrl?: string; apiKey?: string; createRoutingRule: boolean }
  ): Observable<MarketplaceInstallOutcome> {
    return this.http.post<MarketplaceInstallOutcome>(
      `${this.apiBase}/marketplace/templates/${encodeURIComponent(templateCode)}/install?siteId=${encodeURIComponent(siteId)}`,
      payload
    );
  }

  // --- Feature #3: Drift, SLA & Clinical Agreement Analytics ---
  getAnalyticsOverview(siteId: string, range: '24h' | '7d' | '30d'): Observable<AnalyticsOverview> {
    return this.http.get<AnalyticsOverview>(
      `${this.apiBase}/analytics/overview?siteId=${encodeURIComponent(siteId)}&range=${encodeURIComponent(range)}`
    );
  }

  exportAnalyticsReport(
    siteId: string,
    range: '24h' | '7d' | '30d',
    format: 'csv' | 'pdf'
  ): Observable<HttpResponse<Blob>> {
    return this.http.get(
      `${this.apiBase}/analytics/export?siteId=${encodeURIComponent(siteId)}&range=${encodeURIComponent(range)}&format=${format}`,
      { observe: 'response', responseType: 'blob' }
    );
  }

  // --- Features #15 & #12: Governance, Hash Chain, Disk Quota, DPDP Erasure, StgCmt ---
  verifyAuditChain(siteId: string): Observable<HashChainVerification> {
    return this.http.get<HashChainVerification>(
      `${this.apiBase}/audit-events/verify-chain?siteId=${encodeURIComponent(siteId)}`
    );
  }

  exportSignedAuditBundle(siteId: string, format: 'csv' | 'json'): Observable<HttpResponse<Blob>> {
    return this.http.get(
      `${this.apiBase}/audit-events/export?siteId=${encodeURIComponent(siteId)}&format=${format}`,
      { observe: 'response', responseType: 'blob' }
    );
  }

  getDiskQuota(siteId: string): Observable<DiskQuotaStatus> {
    return this.http.get<DiskQuotaStatus>(
      `${this.apiBase}/governance/disk-quota?siteId=${encodeURIComponent(siteId)}`
    );
  }

  triggerEmergencyWorkingCopyCleanup(
    siteId: string
  ): Observable<{ cleanedWorkingCopies: number; originalRepoUntouched: boolean }> {
    return this.http.post<{ cleanedWorkingCopies: number; originalRepoUntouched: boolean }>(
      `${this.apiBase}/governance/disk-quota/emergency-cleanup?siteId=${encodeURIComponent(siteId)}`,
      {}
    );
  }

  listDpdpErasureRequests(siteId: string): Observable<DpdpErasureRequest[]> {
    return this.http.get<DpdpErasureRequest[]>(
      `${this.apiBase}/governance/dpdp-erasure?siteId=${encodeURIComponent(siteId)}`
    );
  }

  executeDpdpErasure(
    siteId: string,
    payload: { patientIdOrHash: string; requestReference: string; reason: string }
  ): Observable<DpdpErasureRequest> {
    return this.http.post<DpdpErasureRequest>(
      `${this.apiBase}/governance/dpdp-erasure?siteId=${encodeURIComponent(siteId)}`,
      payload
    );
  }

  listStorageCommitments(siteId: string): Observable<StorageCommitmentRecord[]> {
    return this.http.get<StorageCommitmentRecord[]>(
      `${this.apiBase}/governance/storage-commitments?siteId=${encodeURIComponent(siteId)}`
    );
  }

  triggerBlobDownload(blob: Blob, fallbackFileName: string, contentDisposition?: string | null): void {
    let fileName = fallbackFileName;
    if (contentDisposition) {
      const match = /filename="?([^";]+)"?/i.exec(contentDisposition);
      if (match && match[1]) {
        fileName = match[1];
      }
    }
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  }
}
