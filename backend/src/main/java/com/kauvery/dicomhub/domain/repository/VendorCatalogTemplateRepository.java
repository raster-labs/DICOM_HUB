package com.kauvery.dicomhub.domain.repository;

import com.kauvery.dicomhub.domain.entity.VendorCatalogTemplate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface VendorCatalogTemplateRepository extends JpaRepository<VendorCatalogTemplate, UUID> {
    List<VendorCatalogTemplate> findByActiveTrueOrderByTemplateCodeAsc();
    Optional<VendorCatalogTemplate> findByTemplateCode(String templateCode);
}
