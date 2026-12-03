#!/usr/bin/env bash
set -euo pipefail

BASE_URL="${BASE_URL:-http://localhost:8080}"
RUN_TAG="${RUN_TAG:-$(date +%s)}"
INVOICE_NO="INV-DEMO-${RUN_TAG}"
QRR_REF=$(python3 -c "
table = [0, 9, 4, 6, 8, 2, 7, 1, 3, 5]
base = ('21' + '${RUN_TAG}'.zfill(24))[:26]
carry = 0
for ch in base:
    carry = table[(carry + int(ch)) % 10]
print(base + str((10 - carry) % 10))
")
OUT_PDF="/tmp/demo-qrbill-${RUN_TAG}.pdf"

echo "1) Checking service health at ${BASE_URL}/actuator/health ..."
curl -fsS "${BASE_URL}/actuator/health"
echo ""

echo "2) Issuing a Swiss QR-Bill invoice (${INVOICE_NO}, CHF 1,250.00, QR-IBAN + QRR ${QRR_REF}) ..."
INVOICE_JSON=$(curl -fsS -X POST "${BASE_URL}/api/v1/invoices" \
  -H "Content-Type: application/json" \
  -d '{
    "invoiceNumber": "'"${INVOICE_NO}"'",
    "creditorIban": "CH4431999123000889012",
    "creditorAddress": {
      "name": "Alpen Precision AG",
      "street": "Bahnhofstrasse",
      "houseNumber": "12",
      "postalCode": "8001",
      "town": "Zürich",
      "countryCode": "CH"
    },
    "debtorAddress": {
      "name": "Leman Logistics SA",
      "street": "Rue du Rhône",
      "houseNumber": "40",
      "postalCode": "1204",
      "town": "Genève",
      "countryCode": "CH"
    },
    "referenceType": "QRR",
    "paymentReference": "'"${QRR_REF}"'",
    "currency": "CHF",
    "totalAmount": 1250.00,
    "issueDate": "2026-12-02",
    "dueDate": "2026-12-31",
    "additionalInfo": "Quarterly engineering retainer"
  }')
echo "${INVOICE_JSON}"

INVOICE_ID=$(printf '%s' "${INVOICE_JSON}" | python3 -c "import sys, json; print(json.load(sys.stdin)['id'])")
echo "   Created Invoice ID: ${INVOICE_ID}"

echo "3) Downloading SIX-compliant QR-Bill PDF (French layout) to ${OUT_PDF} ..."
curl -fsS "${BASE_URL}/api/v1/invoices/${INVOICE_ID}/qrbill?format=PDF&language=FR" -o "${OUT_PDF}"
ls -lh "${OUT_PDF}"

CAMT_PAYLOAD='<?xml version="1.0" encoding="UTF-8"?>
<Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
  <BkToCstmrDbtCdtNtfctn>
    <GrpHdr>
      <MsgId>DEMO-CAMT054-'"${RUN_TAG}"'</MsgId>
      <CreDtTm>2026-12-02T15:00:00+01:00</CreDtTm>
    </GrpHdr>
    <Ntfctn>
      <Id>NTF-DEMO-'"${RUN_TAG}"'</Id>
      <Acct><Id><IBAN>CH4431999123000889012</IBAN></Id><Ccy>CHF</Ccy></Acct>
      <Ntry>
        <Amt Ccy="CHF">1250.00</Amt>
        <CdtDbtInd>CRDT</CdtDbtInd>
        <Sts><Cd>BOOK</Cd></Sts>
        <BookgDt><Dt>2026-12-02</Dt></BookgDt>
        <ValDt><Dt>2026-12-02</Dt></ValDt>
        <NtryDtls>
          <TxDtls>
            <Refs><AcctSvcrRef>DEMO-BANK-TX-'"${RUN_TAG}"'</AcctSvcrRef></Refs>
            <Amt Ccy="CHF">1250.00</Amt>
            <CdtDbtInd>CRDT</CdtDbtInd>
            <RmtInf><Strd><CdtrRefInf>
              <Tp><CdOrPrtry><Prtry>QRR</Prtry></CdOrPrtry></Tp>
              <Ref>'"${QRR_REF}"'</Ref>
            </CdtrRefInf></Strd></RmtInf>
          </TxDtls>
        </NtryDtls>
      </Ntry>
    </Ntfctn>
  </BkToCstmrDbtCdtNtfctn>
</Document>'

echo "4) Importing ISO 20022 camt.054.001.08 notification (first upload) ..."
curl -fsS -X POST "${BASE_URL}/api/v1/reconciliation/import/xml?fileName=demo-camt054.xml" \
  -H "Content-Type: application/xml" \
  -d "${CAMT_PAYLOAD}"
echo ""

echo "5) Re-uploading identical camt.054.001.08 payload (verifying SHA-256 idempotent replay) ..."
curl -fsS -X POST "${BASE_URL}/api/v1/reconciliation/import/xml?fileName=demo-camt054.xml" \
  -H "Content-Type: application/xml" \
  -d "${CAMT_PAYLOAD}"
echo ""

echo "6) Fetching Swiss KMU double-entry trial balance (CHF) ..."
curl -fsS "${BASE_URL}/api/v1/ledger/trial-balance?currency=CHF"
echo ""
