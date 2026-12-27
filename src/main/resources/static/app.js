(() => {
    'use strict';

    const state = {
        invoices: [],
        batches: [],
        manualReviews: [],
        ledgerEntries: [],
        trialBalance: null,
        trialCurrency: 'CHF',
        selectedInvoiceId: null,
        qrLanguage: 'FR',
        lastPaymentTx: null,
        lastXmlPayload: ''
    };

    const $ = (sel, root = document) => root.querySelector(sel);
    const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));

    function escapeHtml(value) {
        return String(value ?? '')
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    function fmtMoney(amount, ccy = 'CHF') {
        const num = Number(amount ?? 0);
        return `${ccy} ${num.toLocaleString('fr-CH', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
    }

    function showToast(message, kind = 'ok') {
        const bar = $('#toast-bar');
        bar.textContent = message;
        bar.className = `toast-line is-${kind}`;
        bar.hidden = false;
        clearTimeout(showToast._timer);
        showToast._timer = setTimeout(() => {
            bar.hidden = true;
        }, 4200);
    }

    async function apiFetch(url, options = {}) {
        const res = await fetch(url, options);
        const contentType = res.headers.get('content-type') || '';
        const text = await res.text();
        let data = null;
        if (text && (contentType.includes('json') || contentType.includes('problem+json'))) {
            try {
                data = JSON.parse(text);
            } catch {
                data = text;
            }
        } else {
            data = text;
        }
        if (!res.ok) {
            const detail = data && typeof data === 'object'
                ? (data.detail || data.title || JSON.stringify(data))
                : (text || `HTTP ${res.status}`);
            const err = new Error(detail);
            err.status = res.status;
            err.body = data;
            throw err;
        }
        return { status: res.status, data };
    }

    function generateQrr(base26Digits) {
        const table = [0, 9, 4, 6, 8, 2, 7, 1, 3, 5];
        let carry = 0;
        for (let i = 0; i < base26Digits.length; i++) {
            carry = table[(carry + Number(base26Digits[i])) % 10];
        }
        return base26Digits + String((10 - carry) % 10);
    }

    function generateScor(rawBody) {
        const body = rawBody.toUpperCase().replace(/[^A-Z0-9]/g, '').slice(0, 21);
        const rearranged = `${body}RF00`;
        let expanded = '';
        for (const ch of rearranged) {
            expanded += (ch >= 'A' && ch <= 'Z') ? String(ch.charCodeAt(0) - 55) : ch;
        }
        let remainder = 0n;
        for (const digit of expanded) {
            remainder = (remainder * 10n + BigInt(digit)) % 97n;
        }
        return `RF${String(98n - remainder).padStart(2, '0')}${body}`;
    }

    async function refreshAll() {
        try {
            const [invRes, batchRes, reviewRes, ledgerRes, tbRes] = await Promise.all([
                apiFetch('/api/v1/invoices'),
                apiFetch('/api/v1/reconciliation/batches'),
                apiFetch('/api/v1/reconciliation/manual-review'),
                apiFetch('/api/v1/ledger/entries'),
                apiFetch(`/api/v1/ledger/trial-balance?currency=${state.trialCurrency}`)
            ]);
            state.invoices = invRes.data;
            state.batches = batchRes.data;
            state.manualReviews = reviewRes.data;
            state.ledgerEntries = ledgerRes.data;
            state.trialBalance = tbRes.data;

            if (!state.selectedInvoiceId || !state.invoices.some(i => i.id === state.selectedInvoiceId)) {
                state.selectedInvoiceId = state.invoices[0]?.id || null;
            }

            renderAll();
        } catch (err) {
            showToast(`Erreur de chargement : ${err.message}`, 'error');
        }
    }

    function renderAll() {
        renderSidebar();
        renderInvoices();
        renderInspector();
        renderSuspenseQueue();
        renderBatches();
        renderTrialBalance();
        renderJournalEntries();
        renderChaosTargetSelect();
    }

    function renderSidebar() {
        const tb = state.trialBalance;
        const badge = $('#sidebar-balance-badge');
        const fig = $('#sidebar-balance-total');
        if (tb) {
            badge.textContent = tb.balanced ? 'ÉQUILIBRÉ' : 'DÉSÉQUILIBRE';
            badge.className = `mono ${tb.balanced ? 'status-ok' : 'status-err'}`;
            fig.textContent = fmtMoney(tb.totalDebit, tb.currency);
        }
        $('#nav-count-invoices').textContent = String(state.invoices.length);
        $('#nav-count-suspense').textContent = String(state.manualReviews.length);
        $('#nav-count-batches').textContent = String(state.batches.length);
        $('#nav-count-entries').textContent = String(state.ledgerEntries.length);

        const open = state.invoices.filter(i => i.status === 'OPEN' || i.status === 'PARTIALLY_PAID');
        const openSum = open.reduce((s, i) => s + Number(i.remainingAmount || 0), 0);
        $('#invoices-summary').textContent = `${open.length} ouvertes · ${fmtMoney(openSum, 'CHF')} à encaisser`;
    }

    function stateClass(status) {
        if (status === 'PAID' || status === 'COMPLETED') return 'is-ok';
        if (status === 'PARTIALLY_PAID' || status === 'OVERPAID') return 'is-warn';
        if (status === 'CANCELLED' || status === 'FAILED') return 'is-err';
        return '';
    }

    function renderInvoices() {
        const tbody = $('#invoices-tbody');
        if (!state.invoices.length) {
            tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Aucune facture. Cliquez sur « Démo Suisse » dans la barre latérale.</td></tr>';
            return;
        }
        tbody.innerHTML = state.invoices.map(inv => `
            <tr data-inv-id="${escapeHtml(inv.id)}" class="${inv.id === state.selectedInvoiceId ? 'is-selected' : ''}">
                <td class="mono"><strong>${escapeHtml(inv.invoiceNumber)}</strong></td>
                <td>${escapeHtml(inv.debtorAddress?.name)}</td>
                <td class="mono muted-text">${escapeHtml(inv.referenceType)}</td>
                <td class="num mono">${escapeHtml(fmtMoney(inv.totalAmount, inv.currency))}</td>
                <td class="num mono">${escapeHtml(fmtMoney(inv.paidAmount, inv.currency))}</td>
                <td><span class="state-text ${stateClass(inv.status)}">${escapeHtml(inv.status)}</span></td>
            </tr>
        `).join('');

        $$('tr[data-inv-id]', tbody).forEach(row => {
            row.addEventListener('click', () => {
                state.selectedInvoiceId = row.dataset.invId;
                renderInvoices();
                renderInspector();
            });
        });
    }

    async function renderInspector() {
        const pane = $('#invoice-inspector');
        const inv = state.invoices.find(i => i.id === state.selectedInvoiceId);
        if (!inv) {
            pane.innerHTML = '<div class="inspector-empty muted-text">Sélectionnez une facture pour inspecter son bulletin QR-Bill officiel (SVG/PDF) et son état comptable.</div>';
            return;
        }
        pane.innerHTML = `
            <div class="inspector-head">
                <div>
                    <div class="mono" style="font-weight:600">${escapeHtml(inv.invoiceNumber)}</div>
                    <div class="muted-text">${escapeHtml(inv.debtorAddress?.name)} · ${escapeHtml(inv.debtorAddress?.town)}</div>
                </div>
                <span class="state-text ${stateClass(inv.status)}">${escapeHtml(inv.status)}</span>
            </div>
            <dl class="inspector-kv">
                <dt>IBAN créancier</dt><dd class="mono">${escapeHtml(inv.creditorIban)}</dd>
                <dt>Référence ${escapeHtml(inv.referenceType)}</dt><dd class="mono">${escapeHtml(inv.normalizedReference)}</dd>
                <dt>Échéance</dt><dd class="mono">${escapeHtml(inv.dueDate)}</dd>
                <dt>Reste dû</dt><dd class="mono">${escapeHtml(fmtMoney(inv.remainingAmount, inv.currency))}</dd>
            </dl>
            <div style="display:flex;justify-content:space-between;align-items:center;gap:8px">
                <span class="muted-text mono">BULLETIN QR-BILL (SIX SPS)</span>
                <div style="display:flex;gap:6px;align-items:center">
                    <select id="insp-qr-lang" class="btn btn-sm" aria-label="Langue QR-Bill">
                        <option value="FR" ${state.qrLanguage === 'FR' ? 'selected' : ''}>FR</option>
                        <option value="DE" ${state.qrLanguage === 'DE' ? 'selected' : ''}>DE</option>
                        <option value="IT" ${state.qrLanguage === 'IT' ? 'selected' : ''}>IT</option>
                        <option value="EN" ${state.qrLanguage === 'EN' ? 'selected' : ''}>EN</option>
                    </select>
                    <a class="btn btn-sm" href="/api/v1/invoices/${escapeHtml(inv.id)}/qrbill?format=PDF&language=${state.qrLanguage}" target="_blank" rel="noopener">PDF ↗</a>
                    ${inv.status === 'OPEN' ? `<button id="insp-cancel-inv" class="btn btn-sm btn-danger-outline" type="button">Annuler</button>` : ''}
                </div>
            </div>
            <div id="insp-qrbill-svg" class="qrbill-frame">
                <div class="muted-text mono">Chargement SVG...</div>
            </div>
        `;

        $('#insp-qr-lang', pane).addEventListener('change', (e) => {
            state.qrLanguage = e.target.value;
            renderInspector();
        });

        const cancelBtn = $('#insp-cancel-inv', pane);
        if (cancelBtn) {
            cancelBtn.addEventListener('click', () => cancelInvoice(inv.id));
        }

        try {
            const res = await fetch(`/api/v1/invoices/${inv.id}/qrbill?format=SVG&language=${state.qrLanguage}`);
            if (!res.ok) throw new Error(`HTTP ${res.status}`);
            const svg = await res.text();
            if (state.selectedInvoiceId === inv.id) {
                $('#insp-qrbill-svg', pane).innerHTML = svg;
            }
        } catch (err) {
            $('#insp-qrbill-svg', pane).innerHTML = `<span class="state-text is-err">${escapeHtml(err.message)}</span>`;
        }
    }

    function renderSuspenseQueue() {
        const container = $('#suspense-list');
        if (!state.manualReviews.length) {
            container.innerHTML = '<div class="empty-state">Aucun suspens en attente dans le compte 1090.</div>';
            return;
        }
        container.innerHTML = state.manualReviews.map(item => `
            <div class="flat-row">
                <div class="flat-row-head">
                    <div>
                        <span class="mono"><strong>${escapeHtml(fmtMoney(item.amount, item.currency))}</strong></span>
                        <span style="margin-left:8px">${escapeHtml(item.debtorName || 'Payeur inconnu')}</span>
                        <span class="mono muted-text" style="margin-left:8px">${escapeHtml(item.bookingDate)} · ${escapeHtml(item.bankTxReference)}</span>
                        <div class="muted-text mono" style="margin-top:3px">Motif : « ${escapeHtml(item.remittanceUnstructured || item.rawReference || '—')} »</div>
                    </div>
                    ${!item.record?.outcome?.startsWith('UNMATCHED_')
                        ? `<button class="btn btn-sm" data-ack="${escapeHtml(item.record?.id)}" type="button">Acquitter</button>`
                        : `<span class="state-text is-warn">${escapeHtml(item.record?.outcome)}</span>`}
                </div>
                ${item.suggestions?.length ? `
                    <table class="candidate-table">
                        <tbody>
                            ${item.suggestions.map(s => `
                                <tr>
                                    <td class="mono"><strong>${escapeHtml(s.invoiceNumber)}</strong></td>
                                    <td>${escapeHtml(s.debtorName)}</td>
                                    <td class="mono">${escapeHtml(fmtMoney(s.remainingAmount, s.currency))}</td>
                                    <td class="mono muted-text">Score ${s.confidenceScore}/100 · ${escapeHtml((s.matchReasons || []).join(', '))}</td>
                                    <td class="num">
                                        <button class="btn btn-primary btn-sm"
                                                data-alloc-rec="${escapeHtml(item.record?.id)}"
                                                data-alloc-inv="${escapeHtml(s.invoiceId)}"
                                                type="button">Affecter</button>
                                    </td>
                                </tr>
                            `).join('')}
                        </tbody>
                    </table>
                ` : '<div class="muted-text">Aucune correspondance suggérée.</div>'}
            </div>
        `).join('');

        $$('[data-alloc-rec]', container).forEach(btn => {
            btn.addEventListener('click', () => allocateSuspense(btn.dataset.allocRec, btn.dataset.allocInv));
        });
        $$('[data-ack]', container).forEach(btn => {
            btn.addEventListener('click', () => acknowledgeReview(btn.dataset.ack));
        });
    }

    function renderBatches() {
        const tbody = $('#batches-tbody');
        if (!state.batches.length) {
            tbody.innerHTML = '<tr><td colspan="6" class="empty-state">Aucun lot ISO 20022 importé.</td></tr>';
            return;
        }
        tbody.innerHTML = state.batches.map(b => `
            <tr>
                <td class="mono">${escapeHtml(b.fileName)}</td>
                <td class="mono">${escapeHtml(b.messageType)} · ${escapeHtml(b.messageId)}</td>
                <td class="mono muted-text">${escapeHtml(b.accountIban)}</td>
                <td class="mono muted-text" title="${escapeHtml(b.fileSha256)}">${escapeHtml((b.fileSha256 || '').slice(0, 14))}…</td>
                <td class="num mono">${b.processedEntries}/${b.totalEntries} (${b.duplicateEntries} doublons)</td>
                <td><span class="state-text ${stateClass(b.status)}">${escapeHtml(b.status)}</span></td>
            </tr>
        `).join('');
    }

    function renderTrialBalance() {
        const tb = state.trialBalance;
        const tbody = $('#trial-balance-tbody');
        const tfoot = $('#trial-balance-tfoot');
        if (!tb || !tb.accounts) {
            tbody.innerHTML = '<tr><td colspan="5" class="empty-state">Aucune donnée.</td></tr>';
            tfoot.innerHTML = '';
            return;
        }
        tbody.innerHTML = tb.accounts.map(acc => `
            <tr>
                <td class="mono"><strong>${escapeHtml(acc.accountCode)}</strong></td>
                <td>${escapeHtml(acc.accountName)}</td>
                <td class="num mono">${escapeHtml(fmtMoney(acc.totalDebit, tb.currency))}</td>
                <td class="num mono">${escapeHtml(fmtMoney(acc.totalCredit, tb.currency))}</td>
                <td class="num mono"><strong>${escapeHtml(fmtMoney(acc.netBalance, tb.currency))}</strong></td>
            </tr>
        `).join('');
        tfoot.innerHTML = `
            <tr>
                <td colspan="2" class="mono">TOTAL (${tb.balanced ? 'DÉBIT == CRÉDIT' : 'DÉSÉQUILIBRE'})</td>
                <td class="num mono">${escapeHtml(fmtMoney(tb.totalDebit, tb.currency))}</td>
                <td class="num mono">${escapeHtml(fmtMoney(tb.totalCredit, tb.currency))}</td>
                <td class="num mono">${tb.balanced ? '0.00' : 'ERR'}</td>
            </tr>
        `;
    }

    function renderJournalEntries() {
        const container = $('#journal-list');
        if (!state.ledgerEntries.length) {
            container.innerHTML = '<div class="empty-state">Aucune écriture au grand livre.</div>';
            return;
        }
        const reversedIds = new Set(
            state.ledgerEntries.filter(e => e.reversalOfEntryId).map(e => e.reversalOfEntryId)
        );
        container.innerHTML = state.ledgerEntries.slice().reverse().map(entry => {
            const isReversal = Boolean(entry.reversalOfEntryId);
            const alreadyReversed = reversedIds.has(entry.id);
            const canDirectReverse = entry.entryType === 'BANK_CHARGE' && !isReversal && !alreadyReversed;
            return `
                <div class="journal-entry">
                    <div class="journal-entry-head">
                        <div>
                            <span class="mono"><strong>#${entry.entryNumber ?? '—'}</strong> · ${escapeHtml(entry.entryType)}</span>
                            <span class="mono muted-text" style="margin-left:8px">${escapeHtml(entry.postingDate)} · ${escapeHtml(entry.createdBy || 'system')}</span>
                            <div class="muted-text" style="margin-top:2px">${escapeHtml(entry.description)}</div>
                        </div>
                        <div>
                            ${isReversal ? '<span class="state-text is-err">REVERSAL</span>' : ''}
                            ${canDirectReverse ? `<button class="btn btn-sm" data-reverse="${escapeHtml(entry.id)}" type="button">Contre-passer</button>` : ''}
                            ${alreadyReversed ? '<span class="state-text">ANNULÉE</span>' : ''}
                        </div>
                    </div>
                    ${(entry.lines || []).map(l => `
                        <div class="journal-posting">
                            <span class="mono">${escapeHtml(l.accountCode)}</span>
                            <span>${escapeHtml(l.accountName)}</span>
                            <span class="num mono">${l.side === 'DEBIT' ? escapeHtml(fmtMoney(l.amount, l.currency)) : ''}</span>
                            <span class="num mono">${l.side === 'CREDIT' ? escapeHtml(fmtMoney(l.amount, l.currency)) : ''}</span>
                        </div>
                    `).join('')}
                </div>
            `;
        }).join('');

        $$('[data-reverse]', container).forEach(btn => {
            btn.addEventListener('click', () => reverseEntry(btn.dataset.reverse));
        });
    }

    function renderChaosTargetSelect() {
        const select = $('#chaos-target-invoice');
        const candidates = state.invoices.filter(i => i.status === 'OPEN' || i.status === 'PARTIALLY_PAID');
        if (!candidates.length) {
            select.innerHTML = '<option value="">Aucune facture ouverte</option>';
            return;
        }
        const prev = select.value;
        select.innerHTML = candidates.map(i => `
            <option value="${escapeHtml(i.id)}">
                ${escapeHtml(i.invoiceNumber)} · ${escapeHtml(i.debtorAddress?.name)} (${fmtMoney(i.remainingAmount, i.currency)})
            </option>
        `).join('');
        if (candidates.some(c => c.id === prev)) select.value = prev;
    }

    // --- Mutations ---
    async function cancelInvoice(id) {
        try {
            await apiFetch(`/api/v1/invoices/${id}/cancel`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ reason: 'Annulation depuis Swiss Reconciler' })
            });
            showToast('Facture annulée et contre-passée.');
            await refreshAll();
        } catch (err) {
            showToast(`Erreur : ${err.message}`, 'error');
        }
    }

    async function allocateSuspense(recordId, invoiceId) {
        try {
            await apiFetch(`/api/v1/reconciliation/manual-review/${recordId}/allocate`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', 'X-Actor': 'cockpit-auditor' },
                body: JSON.stringify({ invoiceId, resolutionNote: 'Lettrage manuel' })
            });
            showToast('Suspens 1090 lettré vers 1100.');
            await refreshAll();
        } catch (err) {
            showToast(`Erreur (${err.status || 'ERR'}) : ${err.message}`, 'error');
        }
    }

    async function acknowledgeReview(recordId) {
        try {
            await apiFetch(`/api/v1/reconciliation/manual-review/${recordId}/acknowledge`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', 'X-Actor': 'cockpit-auditor' },
                body: JSON.stringify({ resolutionNote: 'Acquitté' })
            });
            showToast('Anomalie acquittée.');
            await refreshAll();
        } catch (err) {
            showToast(`Erreur : ${err.message}`, 'error');
        }
    }

    async function reverseEntry(entryId) {
        try {
            await apiFetch(`/api/v1/ledger/entries/${entryId}/reverse`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json', 'X-Actor': 'cockpit-auditor' },
                body: JSON.stringify({ reason: 'Contre-passation manuelle' })
            });
            showToast('Écriture inverse ajoutée au journal.');
            await refreshAll();
        } catch (err) {
            showToast(`Erreur : ${err.message}`, 'error');
        }
    }

    // --- Simulator ---
    function buildCamt054Xml({ txId, msgId, iban, amount, debtorName, refType, refValue, ustrd }) {
        const now = new Date().toISOString().slice(0, 19) + '+01:00';
        const today = new Date().toISOString().slice(0, 10);
        const rmtBlock = refValue
            ? `<Strd><CdtrRefInf><Tp><CdOrPrtry>${refType === 'QRR' ? '<Prtry>QRR</Prtry>' : '<Cd>SCOR</Cd>'}</CdOrPrtry></Tp><Ref>${refValue}</Ref></CdtrRefInf></Strd>`
            : `<Ustrd>${ustrd || 'Virement sans reference'}</Ustrd>`;

        return `<?xml version="1.0" encoding="UTF-8"?>
<Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">
    <BkToCstmrDbtCdtNtfctn>
        <GrpHdr>
            <MsgId>${msgId}</MsgId>
            <CreDtTm>${now}</CreDtTm>
        </GrpHdr>
        <Ntfctn>
            <Id>NTF-${txId}</Id>
            <Acct><Id><IBAN>${iban}</IBAN></Id><Ccy>CHF</Ccy></Acct>
            <Ntry>
                <NtryRef>SIM-${txId}</NtryRef>
                <Amt Ccy="CHF">${amount}</Amt>
                <CdtDbtInd>CRDT</CdtDbtInd>
                <Sts><Cd>BOOK</Cd></Sts>
                <BookgDt><Dt>${today}</Dt></BookgDt>
                <ValDt><Dt>${today}</Dt></ValDt>
                <AcctSvcrRef>NTRY-${txId}</AcctSvcrRef>
                <NtryDtls>
                    <TxDtls>
                        <Refs><AcctSvcrRef>${txId}</AcctSvcrRef><EndToEndId>E2E-${txId}</EndToEndId></Refs>
                        <Amt Ccy="CHF">${amount}</Amt>
                        <CdtDbtInd>CRDT</CdtDbtInd>
                        <RltdPties><Dbtr><Pty><Nm>${debtorName}</Nm></Pty></Dbtr></RltdPties>
                        <RmtInf>${rmtBlock}</RmtInf>
                    </TxDtls>
                </NtryDtls>
            </Ntry>
        </Ntfctn>
    </BkToCstmrDbtCdtNtfctn>
</Document>`;
    }

    function buildCamt053DuplicateXml(tx) {
        const now = new Date().toISOString().slice(0, 19) + '+01:00';
        const today = new Date().toISOString().slice(0, 10);
        const rmtBlock = tx.refValue
            ? `<Strd><CdtrRefInf><Tp><CdOrPrtry>${tx.refType === 'QRR' ? '<Prtry>QRR</Prtry>' : '<Cd>SCOR</Cd>'}</CdOrPrtry></Tp><Ref>${tx.refValue}</Ref></CdtrRefInf></Strd>`
            : '<Ustrd>Doublon EOD camt.053</Ustrd>';

        return `<?xml version="1.0" encoding="UTF-8"?>
<Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08">
    <BkToCstmrStmt>
        <GrpHdr><MsgId>MSG-EOD-${Date.now()}</MsgId><CreDtTm>${now}</CreDtTm></GrpHdr>
        <Stmt>
            <Id>STMT-EOD-${Date.now()}</Id>
            <Acct><Id><IBAN>${tx.iban}</IBAN></Id><Ccy>CHF</Ccy></Acct>
            <Ntry>
                <NtryRef>EOD-${tx.txId}</NtryRef>
                <Amt Ccy="CHF">${tx.amount}</Amt>
                <CdtDbtInd>CRDT</CdtDbtInd>
                <Sts><Cd>BOOK</Cd></Sts>
                <BookgDt><Dt>${today}</Dt></BookgDt>
                <ValDt><Dt>${today}</Dt></ValDt>
                <AcctSvcrRef>EOD-NTRY-${tx.txId}</AcctSvcrRef>
                <NtryDtls>
                    <TxDtls>
                        <Refs><AcctSvcrRef>${tx.txId}</AcctSvcrRef><EndToEndId>E2E-${tx.txId}</EndToEndId></Refs>
                        <Amt Ccy="CHF">${tx.amount}</Amt>
                        <CdtDbtInd>CRDT</CdtDbtInd>
                        <RmtInf>${rmtBlock}</RmtInf>
                    </TxDtls>
                </NtryDtls>
            </Ntry>
        </Stmt>
    </BkToCstmrStmt>
</Document>`;
    }

    async function executeScenario(scenario) {
        const targetInv = state.invoices.find(i => i.id === $('#chaos-target-invoice').value) || state.invoices[0];
        let xml = '';
        let fileName = `sim-${scenario}-${Date.now()}.xml`;

        if (scenario === 'xxe') {
            xml = `<?xml version="1.0" encoding="UTF-8"?>\n<!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>\n<Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.054.001.08">\n    <BkToCstmrDbtCdtNtfctn><GrpHdr><MsgId>&xxe;</MsgId></GrpHdr></BkToCstmrDbtCdtNtfctn>\n</Document>`;
        } else if (scenario === 'duplicate') {
            if (state.lastPaymentTx) {
                xml = buildCamt053DuplicateXml(state.lastPaymentTx);
                fileName = `eod-camt053-${Date.now()}.xml`;
            } else if (state.lastXmlPayload) {
                xml = state.lastXmlPayload;
            } else {
                showToast('Exécutez d’abord un paiement pour simuler un doublon.', 'error');
                return;
            }
        } else {
            if (!targetInv) {
                showToast('Aucune facture ouverte. Cliquez sur « Démo Suisse ».', 'error');
                return;
            }
            const uid = String(Date.now()).slice(-6);
            const remaining = Number(targetInv.remainingAmount || targetInv.totalAmount);
            let amount = remaining.toFixed(2);
            let refValue = targetInv.normalizedReference;
            let ustrd = null;

            if (scenario === 'partial') amount = Math.max(10, remaining * 0.4).toFixed(2);
            if (scenario === 'overpayment') amount = (remaining + 150).toFixed(2);
            if (scenario === 'suspense') {
                refValue = null;
                ustrd = `Reglement ${targetInv.debtorAddress?.name || 'Client'} sans QRR`;
            }

            const txMeta = {
                txId: `CH-SIM-${uid}`,
                msgId: `MSG-SIM-${uid}`,
                iban: targetInv.creditorIban,
                amount,
                debtorName: targetInv.debtorAddress?.name || 'Client Suisse SA',
                refType: targetInv.referenceType,
                refValue,
                ustrd
            };
            state.lastPaymentTx = txMeta;
            xml = buildCamt054Xml(txMeta);
        }

        state.lastXmlPayload = xml;
        $('#chaos-xml-editor').value = xml;
        await submitXmlPayload(fileName, xml);
    }

    async function submitXmlPayload(fileName, xml) {
        const traceEl = $('#chaos-http-trace');
        const statusEl = $('#trace-status');
        statusEl.textContent = 'Envoi...';
        const t0 = performance.now();
        try {
            const { status, data } = await apiFetch(
                `/api/v1/reconciliation/import/xml?fileName=${encodeURIComponent(fileName)}`,
                { method: 'POST', headers: { 'Content-Type': 'application/xml' }, body: xml }
            );
            const ms = Math.round(performance.now() - t0);
            statusEl.textContent = `HTTP ${status} · ${ms} ms`;
            statusEl.className = 'mono state-text is-ok';
            traceEl.textContent = JSON.stringify(data, null, 2);
            showToast(`Flux traité (${status})${data.idempotentReplay ? ' — Rejeu idempotent' : ''}.`);
            await refreshAll();
        } catch (err) {
            const ms = Math.round(performance.now() - t0);
            statusEl.textContent = `HTTP ${err.status || 422} · ${ms} ms`;
            statusEl.className = 'mono state-text is-err';
            traceEl.textContent = JSON.stringify(err.body || err.message, null, 2);
            showToast(`Rejet sécurisé HTTP ${err.status || 422} : ${err.message}`, 'error');
        }
    }

    async function runConcurrentRace() {
        const suspenseItem = state.manualReviews.find(r => r.record?.outcome?.startsWith('UNMATCHED_'));
        const targetInv = state.invoices.find(i => i.status === 'OPEN' || i.status === 'PARTIALLY_PAID');
        if (!suspenseItem || !targetInv) {
            showToast('Requiert 1 suspens 1090 et 1 facture ouverte.', 'error');
            return;
        }
        const recordId = suspenseItem.record.id;
        const invoiceId = suspenseItem.suggestions?.[0]?.invoiceId || targetInv.id;

        const fire = (actor) => fetch(`/api/v1/reconciliation/manual-review/${recordId}/allocate`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', 'X-Actor': actor },
            body: JSON.stringify({ invoiceId, resolutionNote: `Race (${actor})` })
        }).then(async r => ({ actor, status: r.status }));

        const results = await Promise.all([fire('thread-alpha'), fire('thread-beta')]);
        const box = $('#race-results');
        box.hidden = false;
        box.innerHTML = results.map(r => {
            const won = r.status >= 200 && r.status < 300;
            return `
                <div class="race-row mono">
                    <span class="state-text ${won ? 'is-ok' : 'is-err'}">${escapeHtml(r.actor)} → HTTP ${r.status}</span>
                    <span class="muted-text" style="margin-left:8px">${won ? 'Lettrage commité' : 'Rejeté (@Version)'}</span>
                </div>
            `;
        }).join('');
        await refreshAll();
    }

    function initEvents() {
        $('#btn-mobile-menu').addEventListener('click', () => {
            $('#sidebar').classList.toggle('is-open');
        });

        $$('.side-link').forEach(link => {
            link.addEventListener('click', () => {
                $$('.side-link').forEach(l => l.classList.remove('is-active'));
                $$('.view').forEach(v => v.classList.remove('is-active'));
                link.classList.add('is-active');
                $(`#view-${link.dataset.view}`).classList.add('is-active');
                $('#sidebar').classList.remove('is-open');
            });
        });

        $('#btn-theme').addEventListener('click', () => {
            const root = document.documentElement;
            const next = root.dataset.theme === 'dark' ? 'light' : 'dark';
            root.dataset.theme = next;
            $('#btn-theme').textContent = next === 'dark' ? 'Mode clair' : 'Mode sombre';
        });

        $('#btn-seed').addEventListener('click', async () => {
            try {
                await apiFetch('/api/v1/sandbox/seed', { method: 'POST' });
                state.lastPaymentTx = null;
                state.lastXmlPayload = '';
                showToast('Jeu de données suisse initialisé.');
                await refreshAll();
            } catch (err) {
                const msg = err.status === 404
                    ? 'Sandbox désactivé par défaut (démarrez avec SANDBOX_ENABLED=true dans un environnement local isolé).'
                    : `Erreur : ${err.message}`;
                showToast(msg, 'error');
            }
        });

        $('#btn-reset').addEventListener('click', async () => {
            try {
                await apiFetch('/api/v1/sandbox/reset', { method: 'POST' });
                state.lastPaymentTx = null;
                state.lastXmlPayload = '';
                showToast('Base transactionnelle vidée.');
                await refreshAll();
            } catch (err) {
                const msg = err.status === 404
                    ? 'Sandbox désactivé par défaut (démarrez avec SANDBOX_ENABLED=true dans un environnement local isolé).'
                    : `Erreur : ${err.message}`;
                showToast(msg, 'error');
            }
        });

        $('#btn-toggle-invoice-form').addEventListener('click', () => {
            const form = $('#invoice-form');
            form.hidden = !form.hidden;
            if (!form.hidden && !form.invoiceNumber.value) {
                form.invoiceNumber.value = `INV-2026-${String(Math.floor(200 + Math.random() * 799))}`;
            }
        });
        $('#btn-cancel-form').addEventListener('click', () => {
            $('#invoice-form').hidden = true;
        });

        $('#invoice-form').addEventListener('submit', async (e) => {
            e.preventDefault();
            const f = e.target;
            const refType = f.referenceType.value;
            const rand6 = String(Math.floor(100000 + Math.random() * 899999));
            const payload = {
                invoiceNumber: f.invoiceNumber.value.trim(),
                creditorIban: refType === 'QRR' ? 'CH4431999123000889012' : 'CH5800791123000889012',
                creditorAddress: {
                    name: 'Helvetia Precision SA',
                    street: 'Rue du Rhône',
                    houseNumber: '42',
                    postalCode: '1204',
                    town: 'Genève',
                    countryCode: 'CH'
                },
                debtorAddress: {
                    name: f.debtorName.value.trim(),
                    street: f.debtorStreet.value.trim(),
                    houseNumber: f.debtorHouse.value.trim(),
                    postalCode: f.debtorZip.value.trim(),
                    town: f.debtorTown.value.trim(),
                    countryCode: 'CH'
                },
                referenceType: refType,
                paymentReference: refType === 'QRR'
                    ? generateQrr(`21000000000313947143${rand6}`)
                    : generateScor(`INV${rand6}`),
                currency: 'CHF',
                totalAmount: Number(f.totalAmount.value),
                issueDate: new Date().toISOString().slice(0, 10),
                dueDate: new Date(Date.now() + 30 * 86400000).toISOString().slice(0, 10),
                additionalInfo: 'Facture émise depuis Swiss Reconciler'
            };
            try {
                const { data } = await apiFetch('/api/v1/invoices', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify(payload)
                });
                state.selectedInvoiceId = data.id;
                f.hidden = true;
                f.invoiceNumber.value = '';
                showToast(`Facture ${payload.invoiceNumber} émise.`);
                await refreshAll();
            } catch (err) {
                showToast(`Erreur : ${err.message}`, 'error');
            }
        });

        $$('[data-scenario]').forEach(btn => {
            btn.addEventListener('click', () => executeScenario(btn.dataset.scenario));
        });

        $('#btn-send-custom-xml').addEventListener('click', () => {
            const xml = $('#chaos-xml-editor').value;
            if (xml.trim()) submitXmlPayload(`custom-${Date.now()}.xml`, xml);
        });

        $('#btn-run-race').addEventListener('click', runConcurrentRace);

        $$('.seg-btn[data-ccy]').forEach(btn => {
            btn.addEventListener('click', async () => {
                $$('.seg-btn[data-ccy]').forEach(b => b.classList.remove('is-active'));
                btn.classList.add('is-active');
                state.trialCurrency = btn.dataset.ccy;
                await refreshAll();
            });
        });
    }

    initEvents();
    refreshAll();
})();
