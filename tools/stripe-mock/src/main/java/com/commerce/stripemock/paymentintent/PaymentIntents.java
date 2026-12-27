package com.commerce.stripemock.paymentintent;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
interface PaymentIntents extends JpaRepository<PaymentIntent, String> {}
