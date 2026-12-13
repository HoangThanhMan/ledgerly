package dev.ledgerly.identity.internal.application;

import dev.ledgerly.identity.Merchants;
import dev.ledgerly.identity.internal.persistence.MerchantRepository;
import dev.ledgerly.identity.internal.persistence.MerchantRepository.MerchantRow;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MerchantDirectory implements Merchants {

    private final MerchantService merchants;
    private final MerchantRepository rows;

    MerchantDirectory(MerchantService merchants, MerchantRepository rows) {
        this.merchants = merchants;
        this.rows = rows;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Merchant> find(UUID merchantId) {
        return merchants
                .find(merchantId)
                .map(merchant -> new Merchant(
                        merchant.id(),
                        merchant.name(),
                        Plan.valueOf(merchant.plan().name())));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Plan> plans(Collection<UUID> merchantIds) {
        return rows.findAll(merchantIds).stream()
                .collect(Collectors.toMap(MerchantRow::id, merchant -> Plan.valueOf(merchant.plan())));
    }
}
