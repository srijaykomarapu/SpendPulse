package com.spendpulse.category;

import com.spendpulse.category.CategoryService.Signal;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CategorySignalTest {
    @Test
    void signalKeepsMerchantPaymentModeAndDirectionForTheModel() {
        Signal signal = new Signal("  City Café ", "flat white", "UPI Pay", "EXPENSE");
        assertEquals("city café", signal.merchantKey());
        assertEquals("city café flat white mode_upi_pay direction_expense", signal.text());
    }

    @Test
    void signalOmitsBlankPaymentMode() {
        Signal signal = new Signal("Book Store", null, " ", "INCOME");
        assertEquals("book store direction_income", signal.text());
    }
}
