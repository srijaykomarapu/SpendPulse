"""Focused unit tests for UPI parsing, the crop pipeline, and subscription periodicity."""

import unittest
from datetime import date, timedelta
from decimal import Decimal
from unittest.mock import Mock

import numpy as np
import cv2

from spendpulse_ml.category_features import transaction_text
from spendpulse_ml.contracts import Box
from spendpulse_ml.ocr import OcrTimedOut, ReceiptOcr, TextSpan, rows_from_spans
from spendpulse_ml.line_items import extract_line_items
from spendpulse_ml.receipt import parse_bill, parse_receipt
from spendpulse_ml.receipt_scan import recognize_receipt
from spendpulse_ml.store_names import extract_store_name
from spendpulse_ml.subscriptions import DetectionRequest, Payment, detect
from spendpulse_ml.upi import parse_upi
from spendpulse_ml.vision import crop_box, decode_photo, enhance_receipt, preview_url


def payments(merchant, amounts, start, step_days):
    return [Payment(merchant=merchant, date=start + timedelta(days=step_days * index), amount=Decimal(str(amount)))
            for index, amount in enumerate(amounts)]


class UpiParsingTest(unittest.TestCase):
    def test_debit_with_payee_handle_amount_and_date(self):
        draft = parse_upi("UPI/DR/473245458898/Campus Cafe/CAFE@OKICICI/125.50/2026-12-01")
        self.assertEqual(draft.merchant.value, "Campus Cafe")
        self.assertEqual(draft.amount.value, "125.50")
        self.assertEqual(draft.date.value, "2026-12-01")
        self.assertEqual(draft.direction, "EXPENSE")
        self.assertEqual(draft.note, "cafe@okicici")

    def test_credit_without_amount_uses_handle_name(self):
        draft = parse_upi("UPI/CR/8489874239/FOO@OKSBI")
        self.assertEqual(draft.direction, "INCOME")
        self.assertEqual(draft.merchant.value, "Foo")
        self.assertIsNone(draft.amount.value)

    def test_payment_link(self):
        draft = parse_upi("upi://pay?pa=STORE%40OKICICI&pn=Corner%20Store&am=199.00&cu=INR")
        self.assertEqual(draft.merchant.value, "Corner Store")
        self.assertEqual(draft.amount.value, "199.00")
        self.assertEqual(draft.direction, "EXPENSE")

    def test_invalid_descriptions_are_rejected(self):
        for text in ("not a upi string", "upi://pay?pa=not-a-handle&am=10", "upi://pay?pa=a@okicici&am=10&cu=USD"):
            with self.assertRaises(ValueError):
                parse_upi(text)


class CategoryFeaturesTest(unittest.TestCase):
    def test_numbers_are_masked_and_mode_is_kept(self):
        text = transaction_text(merchant="UPI/DR/DMART #1042", note="netflix 473245458898", mode="UPI Pay", direction="EXPENSE")
        self.assertIn("dmart netflix", text)
        self.assertNotIn("1042", text)
        self.assertNotIn("473245458898", text)
        self.assertIn("mode_upi_pay", text)
        self.assertIn("direction_expense", text)


class ReceiptPipelineTest(unittest.TestCase):
    def test_timed_out_receipt_recovers_partial_text_at_lower_resolution(self):
        image = np.zeros((1700, 1200, 3), dtype=np.uint8)
        ocr = Mock(spec=ReceiptOcr)
        ocr.orientation.return_value = 0
        ocr.recognize.side_effect = OcrTimedOut("Text recognition timed out.")
        ocr.orientation_probe.side_effect = [span_row("Example Studio", 10), [], [], []]

        rows, preview, engine, rotation = recognize_receipt(image, ocr)

        self.assertIs(preview, image)
        self.assertEqual(engine, "Tesseract")
        self.assertEqual(rotation, 0)
        self.assertEqual(parse_receipt(rows).merchant.value, "Example Studio")
        self.assertLess(max(ocr.orientation_probe.call_args_list[0].args[0].shape), max(image.shape))

    def test_enhance_crops_and_returns_a_preview(self):
        image = np.full((500, 700, 3), 40, dtype=np.uint8)
        cv2.rectangle(image, (90, 60), (610, 440), (245, 245, 240), -1)
        cv2.putText(image, "TOTAL 297.00", (140, 250), cv2.FONT_HERSHEY_SIMPLEX, 1.1, (10, 10, 10), 3)
        box = Box(x1=0.1, y1=0.1, x2=0.9, y2=0.9, confidence=0.9)
        cropped = crop_box(image, box)
        self.assertLess(cropped.shape[1], image.shape[1])
        enhanced = enhance_receipt(image, box)
        self.assertEqual(enhanced.ndim, 3)
        self.assertTrue(preview_url(enhanced).startswith("data:image/jpeg;base64,"))

    def test_non_image_bytes_are_rejected(self):
        with self.assertRaises(ValueError):
            decode_photo(b"this is not an image")

    def test_receipt_parser_reads_date_tax_and_total(self):
        rows = rows_from_spans([
            TextSpan("CAMPUS CORNER MARKET", 0.95, 10, 10, 300, 35),
            TextSpan("Date: 01/12/2026", 0.92, 10, 50, 260, 75),
            TextSpan("Total Tax 45.00", 0.9, 10, 90, 260, 115),
            TextSpan("Grand Total 297.00", 0.94, 10, 130, 320, 155),
        ])
        draft = parse_receipt(rows)
        self.assertEqual(draft.merchant.value, "CAMPUS CORNER MARKET")
        self.assertEqual(draft.date.value, "2026-12-01")
        self.assertEqual(draft.tax.value, "45.00")
        self.assertEqual(draft.amount.value, "297.00")


def span_row(text, top, height=20, confidence=0.9):
    return [TextSpan(text, confidence, 10, top, 10 + len(text) * 8, top + height)]


class StoreNormalizationTest(unittest.TestCase):
    def rows(self, *lines):
        spans = []
        for index, line in enumerate(lines):
            height = 40 if index == 0 else 20
            spans.extend(span_row(line, index * 30, height))
        return rows_from_spans(spans)

    def test_avenue_supermarts_maps_to_dmart(self):
        store = extract_store_name(self.rows("AVENUE SUPERMARTS LTD", "Store #1042 Mumbai", "Date: 01/12/2026"))
        self.assertEqual(store.merchant, "DMart")
        self.assertEqual(store.normalized_merchant, "dmart")

    def test_reliance_smart_bazar_maps_to_reliance_smart(self):
        store = extract_store_name(self.rows("RELIANCE SMART BAZAR", "Invoice 42"))
        self.assertEqual(store.merchant, "Reliance Smart")

    def test_unknown_store_falls_back_to_header_with_lower_confidence(self):
        store = extract_store_name(self.rows("Sharma Kirana Store", "Main Road"))
        self.assertEqual(store.merchant, "Sharma Kirana Store")
        self.assertLess(store.confidence, 0.7)

    def test_largest_header_wins_over_smaller_first_line(self):
        rows = rows_from_spans(span_row("Welcome", 0, 12) + span_row("MedPlus Pharmacy", 20, 44))
        self.assertEqual(extract_store_name(rows).merchant, "MedPlus")


class LineItemParsingTest(unittest.TestCase):
    def test_product_only_receipt_does_not_guess_a_merchant(self):
        rows = rows_from_spans(span_row("Bag of Cofee 145.00", 0) + span_row("Total 145.00", 30))
        draft, _ = parse_bill(rows)
        self.assertIsNone(draft.merchant.value)
        self.assertEqual([item.item_name for item in extract_line_items(rows)], ["Bag of Cofee"])

    def test_tax_invoice_distinguishes_seller_date_total_and_item_columns(self):
        def invoice_row(top, *cells):
            return [TextSpan(text, 0.99, left, top, left + len(text) * 5, top + 16) for left, text in cells]

        rows = rows_from_spans(
            invoice_row(20, (30, "Example Crop Services Limited"), (600, "Original For Recipient"))
            + invoice_row(40, (30, "(Earlier known as Example Crop Services Pvt Ltd)"), (600, "Tax Invoice"))
            + invoice_row(60, (600, "Invoice Date:20.11.2026"))
            + invoice_row(80, (600, "Due Date : 10.03.2027"))
            + invoice_row(120, (30, "Customer"), (400, "Consignee / Ship to Party"))
            + invoice_row(200, (20, "Sr."), (45, "Description of Goods"), (280, "HSN"), (400, "Qty."),
                          (460, "UOM"), (500, "Rate/"), (560, "SCD / TD"), (660, "Net Value"))
            + invoice_row(230, (25, "1"), (50, "SAMPLE A 10 X 1 LTR"), (290, "12345678"), (410, "200.00"),
                          (465, "L"), (510, "1,560.00"), (580, "0.00"), (670, "312,000.00"))
            + invoice_row(250, (50, "Batch"), (140, "10.06.2026"))
            + invoice_row(280, (25, "2"), (50, "SAMPLE B 20 X 500 ML"), (290, "12345678"), (410, "50.00"),
                          (465, "L"), (510, "1,680.00"), (580, "0.00"), (670, "84,000.00"))
            + invoice_row(340, (20, "TOTAL"), (670, "396,000.00"))
            + invoice_row(370, (540, "CGST 9.00 %"), (670, "35,640.00"))
            + invoice_row(390, (540, "SGST 9.00 %"), (670, "35,640.00"))
            + invoice_row(440, (540, "Net Amount ₹"), (670, "467,280.00"))
        )
        draft, _ = parse_bill(rows)
        self.assertEqual(draft.merchant.value, "Example Crop Services Limited")
        self.assertEqual(draft.date.value, "2026-11-20")
        self.assertEqual(draft.amount.value, "467280.00")
        self.assertEqual(draft.tax.value, "71280.00")
        items = extract_line_items(rows)
        self.assertEqual([item.item_name for item in items], ["SAMPLE A 10 X 1 LTR", "SAMPLE B 20 X 500 ML"])
        self.assertEqual([(item.quantity, item.unit_price, item.total_price) for item in items], [
            (Decimal("200"), Decimal("1560"), Decimal("312000")),
            (Decimal("50"), Decimal("1680"), Decimal("84000")),
        ])

    def test_header_items_gst_and_total_layout(self):
        spans = []
        spans += span_row("AVENUE SUPERMARTS LTD", 0, 40)
        spans += [TextSpan("Item", 0.95, 10, 60, 60, 80), TextSpan("Qty", 0.95, 300, 60, 340, 80),
                  TextSpan("Rate", 0.95, 400, 60, 450, 80), TextSpan("Amount", 0.95, 520, 60, 600, 80)]
        spans += span_row("Amul Taaza Milk 1L 2 30.00 60.00", 100)
        spans += span_row("Parachute Coconut Oil 1 145.50 145.50", 140)
        spans += span_row("Paracetamol 650 1 18.00 18.00", 180)
        spans += span_row("Subtotal 223.50", 220)
        spans += span_row("CGST 11.18", 260)
        spans += span_row("Grand Total 223.50", 300)
        rows = rows_from_spans(spans)

        items = extract_line_items(rows)
        self.assertEqual([item.item_name for item in items],
                         ["Amul Taaza Milk 1L", "Parachute Coconut Oil", "Paracetamol 650"])
        self.assertEqual(items[0].quantity, Decimal("2"))
        self.assertEqual(items[0].unit_price, Decimal("30.00"))
        self.assertEqual(items[0].total_price, Decimal("60.00"))

        draft, store = parse_bill(rows)
        self.assertEqual(store.merchant, "DMart")
        self.assertEqual(draft.merchant.value, "DMart")
        self.assertEqual(draft.amount.value, "223.50")


class SubscriptionPeriodicityTest(unittest.TestCase):
    def test_monthly_fixed_price_hike(self):
        rows = payments("Netflix", [649, 649, 649, 649, 799, 799], date(2026, 1, 15), 30)
        # Shift to the 15th of each month so gaps stay within 28-32 days.
        rows = [Payment(merchant="Netflix", date=date(2026, month, 15), amount=amount)
                for month, amount in zip(range(1, 7), [649, 649, 649, 649, 799, 799], strict=True)]
        found = detect(DetectionRequest(as_of=date(2026, 6, 20), payments=rows))
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0].kind, "FIXED")
        self.assertEqual(found[0].cadence, "MONTHLY")
        self.assertEqual(found[0].projected_amount, Decimal("799.00"))
        self.assertEqual(found[0].previous_price, Decimal("649.00"))
        self.assertEqual(found[0].next_renewal_date, date(2026, 7, 15))

    def test_weekly_variable_refill(self):
        rows = payments("MedPlus Pharmacy", [300, 520, 410, 610, 380, 700], date(2026, 5, 4), 7)
        found = detect(DetectionRequest(as_of=date(2026, 6, 10), payments=rows))
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0].kind, "HABITUAL")
        self.assertEqual(found[0].cadence, "WEEKLY")

    def test_annual_fixed_needs_two_payments(self):
        rows = [Payment(merchant="Amazon Prime", date=date(2025, 6, 1), amount=Decimal("1499")),
                Payment(merchant="Amazon Prime", date=date(2026, 6, 1), amount=Decimal("1499"))]
        found = detect(DetectionRequest(as_of=date(2026, 6, 20), payments=rows))
        self.assertEqual(len(found), 1)
        self.assertEqual(found[0].cadence, "ANNUAL")
        self.assertEqual(found[0].annualized_cost, Decimal("1499.00"))

    def test_irregular_and_expired_series_are_not_reported(self):
        irregular = payments("Random Shop", [100, 140, 90, 220], date(2026, 1, 1), 3)
        irregular[1] = irregular[1].model_copy(update={"date": date(2026, 1, 20)})
        irregular[2] = irregular[2].model_copy(update={"date": date(2026, 3, 5)})
        expired = payments("Old Gym", [500, 500, 500], date(2025, 11, 10), 30)
        found = detect(DetectionRequest(as_of=date(2026, 6, 1), payments=irregular + expired))
        self.assertEqual(found, [])


if __name__ == "__main__":
    unittest.main()
