package com.coffeul.store.infrastructure;

import com.coffeul.auth.api.MemberCredentialPort;
import com.coffeul.store.api.StoreQueryApi;
import com.coffeul.store.api.StoreView;
import com.coffeul.store.domain.Merchant;
import com.coffeul.store.domain.Store;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;

@Component
public class StoreQueryApiImpl implements StoreQueryApi {

    private final StoreRepository storeRepository;
    private final MerchantRepository merchantRepository;
    private final MemberCredentialPort members;

    public StoreQueryApiImpl(StoreRepository storeRepository, MerchantRepository merchantRepository,
                             MemberCredentialPort members) {
        this.storeRepository = storeRepository;
        this.merchantRepository = merchantRepository;
        this.members = members;
    }

    @Override
    public Optional<StoreView> findById(Long storeId) {
        return storeRepository.findById(storeId).map(s -> {
            BigDecimal commissionRate = merchantRepository.findById(s.getMerchantId())
                    .map(Merchant::getCommissionRate)
                    .orElse(BigDecimal.ZERO);
            return new StoreView(s.getId(), s.getName(), s.getStatus(), s.getSchoolId(), commissionRate,
                    s.getCreatedAt(), s.isAppReview());
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<String> findStatusForShare(Long storeId) {
        return storeRepository.findStatusForShare(storeId);
    }

    @Override
    public boolean isReviewCustomer(Long memberId) {
        return findReviewCustomer(memberId).isPresent();
    }

    @Override
    public Optional<StoreView> findForCustomer(Long storeId, Long memberId) {
        var reviewer = findReviewCustomer(memberId);
        return findById(storeId).filter(store -> reviewer
                .map(member -> store.appReview() && store.schoolId().equals(member.schoolId()))
                .orElseGet(() -> !store.appReview()));
    }

    @Override
    public Optional<ReceiptStore> findReceiptStore(Long storeId) {
        return storeRepository.findById(storeId).map(store -> new ReceiptStore(store.getId(), store.getName(),
                merchantRepository.findById(store.getMerchantId())
                        .map(merchant -> new ReceiptSeller(merchant.getBusinessName(), merchant.getRepresentativeName(),
                                merchant.getBusinessRegNo(), merchant.getContactPhone(), merchant.getBusinessAddress()))
                        .orElse(null)));
    }

    private Optional<MemberCredentialPort.MemberCredential> findReviewCustomer(Long memberId) {
        if (memberId == null) return Optional.empty();
        return members.findById(memberId).filter(MemberCredentialPort.MemberCredential::active)
                .filter(MemberCredentialPort.MemberCredential::appReview);
    }
}
