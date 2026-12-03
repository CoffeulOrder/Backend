package com.coffeul.store.infrastructure;

import com.coffeul.store.domain.StorePin;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StorePinRepository extends JpaRepository<StorePin, Long> {
}
