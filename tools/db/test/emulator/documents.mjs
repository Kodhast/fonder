// Testernas påhittade dokument: ett per samling med varje fält satt. Delas av rules- och verktygstesterna.

/** Fast tidpunkt för updatedAt och markören. */
export const STAMP_MILLIS = 1_765_000_000_000;

/**
 * Ett dokument per samling med varje fält satt (påhittat), som steg B:s codecs skriver dem: `[id, data]`, användar-
 * dokumentet som `user`. [stamp] är tidsstämpeln i den SDK som skriver (klientens eller adminens `Timestamp`).
 */
export const validDocuments = (stamp) => ({
  user: { schemaVersion: 1, updatedAt: stamp },
  funds: ['SE0000000001', {
    name: 'Testfonden Global', currency: 'SEK', isin: 'SE0000000001', fondlistaFundId: '1234', instrumentType: 'FUND',
    manualFeePercent: 0.2, updatedAt: stamp,
  }],
  transactions: ['17', {
    fundId: 'SE0000000001', type: 'KOP', epochDay: 20_400, shares: 12.5, pricePerShare: 101.25, fee: 0, dateEstimated: false,
    updatedAt: stamp,
  }],
  switchWatches: ['3', {
    sellIsin: 'SE0000000001', sellFundName: 'Testfonden Global', soldAtEpochDay: 20_401, proceedsKr: 12_345.67, targetLevel: 4,
    sourceRecordId: 9, closedAtEpochDay: 20_430, boughtIsin: 'SE0000000002', closeReason: 'KOPT',
    candidates: [{ isin: 'SE0000000002', name: 'Testfonden Index', navAtStart: 99.5, navAtStartEpochDay: 20_401, source: 'AUTO', position: 0 }],
    sellTransactionId: 17, buyTransactionId: 18, indexOnly: true, updatedAt: stamp,
  }],
  suggestionRecords: ['9', {
    suggestedAtEpochDay: 20_399, planIndex: 0, sellIsin: 'SE0000000001', buyIsin: 'SE0000000002', sellNavAtSuggestion: 100.5,
    buyNavAtSuggestion: 98.25, switchValueKr: 5000, followed: true, batchEpochMillis: 1_762_000_000_000, kind: 'FEE', navEpochDay: 20_398,
    candidates: [{ isin: 'SE0000000002', name: 'Testfonden Index', position: 0, totalFee: 0.2, risk: 4, category: 'Global', fundType: 'Indexfond',
      companyName: 'Testbolaget', developmentOneYear: 12.3 }],
    updatedAt: stamp,
  }],
  suggestionDismissals: ['FEE_SE0000000001_SE0000000002', {
    sellIsin: 'SE0000000001', buyIsin: 'SE0000000002', kind: 'FEE', dismissedAtEpochDay: 20_400, updatedAt: stamp,
  }],
  settings: ['app', {
    riskProfile: { targetAllocation: { 4: 0.6, 6: 0.4 }, answers: { horizon: 'OVER_15_AR', reaction: 'GOR_INGET', goal: 'BALANSERAD' }, targetRiskLevel: 5 },
    accountType: 'ISK_KF', themeMode: 'AUTO', chosenBenchmarkIsin: 'SE0000000002', switchWatchTtlDays: 30,
    targetPortfolio: { weights: [{ fundId: 'SE0000000001', weight: 0.7 }, { fundId: 'SE0000000002', weight: 0.3 }] },
    notificationsEnabled: true, fundSearchChoice: 'AVANZA', tradingPlatform: 'AVANZA', updatedAt: stamp,
  }],
});

export const COLLECTIONS = ['funds', 'transactions', 'switchWatches', 'suggestionRecords', 'suggestionDismissals', 'settings'];
