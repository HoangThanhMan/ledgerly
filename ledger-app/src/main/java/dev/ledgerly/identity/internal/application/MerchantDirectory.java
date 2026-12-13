package dev.ledgerly.identity.internal.application;

import dev.ledgerly.identity.Merchants;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class MerchantDirectory implements Merchants {

    private final MerchantService merchants;

    MerchantDirectory(MerchantService merchants) {
        this.merchants = merchants;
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
}
