const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_scholar_1";
const BOB_UID = "bob_scholar_2";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function pastDate(offsetMs = 2000) {
  return new Date(Date.now() - offsetMs);
}

function validUserProfile(uid) {
  const ts = pastDate(5000);
  return {
    userId: uid,
    displayName: "书院学子",
    ruleScore: 80,
    punishmentThreshold: 60,
    themeState: "SCHOLAR_PAPER",
    backgroundPolicy: "NONE",
    danmakuLevel: "NONE",
    mentorStyle: "STRICT_MASTER",
    emberCount: 1,
    streakDays: 5,
    totalThinkMinutes: 120,
    totalEpiphanies: 8,
    petHealth: 85,
    petLevel: 2,
    petLazyStreak: 0,
    petRecoveryStreak: 0,
    petRunaway: false,
    petNote: "墨灵正守在案前添灯。",
    createdAt: ts,
    updatedAt: ts,
  };
}

function validSession(uid, state = "LOCKED") {
  const ts = pastDate(5000);
  return {
    userId: uid,
    domain: "算法与思维",
    promptTitle: "为什么动态规划需要最优子结构？",
    track: "REGULAR",
    state,
    mentorStyle: "STRICT_MASTER",
    draftText: "",
    stuckPoint: "",
    hintL1: "",
    hintL2: "",
    hintL3: "",
    feynmanDraft: "",
    feynmanProbe: "",
    failCountAtLevel: 0,
    circuitBreakerTripped: false,
    unripeFruit: false,
    nextReforgeEpochMs: 0,
    durationMinutes: 5,
    linkedClueId: "",
    createdAt: ts,
    updatedAt: ts,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write any QiFei collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("habits").get()
  );
});

test("UserProfile: owner create, valid DAMP_DARK transition update, and monotonic guard", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ref = aliceDb.collection("users").doc(ALICE_UID);

  await assertSucceeds(ref.set(validUserProfile(ALICE_UID)));

  // Valid update dropping score below threshold into DAMP_DARK
  await assertSucceeds(
    ref.update({
      ruleScore: 57,
      themeState: "DAMP_DARK",
      backgroundPolicy: "FRONT_CAMERA_SNAP",
      danmakuLevel: "MOCKERY_LEVEL_1",
      petHealth: 57,
      updatedAt: pastDate(1000),
    })
  );

  // Reject decreasing monotonic totalThinkMinutes
  await assertFails(
    ref.update({
      totalThinkMinutes: 10,
      updatedAt: pastDate(500),
    })
  );

  // Reject shadow ghost field
  await assertFails(
    ref.update({
      isAdmin: true,
      updatedAt: pastDate(500),
    })
  );

  // Reject future tampered timestamp
  await assertFails(
    ref.update({
      ruleScore: 90,
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("Cross-user isolation: Bob cannot read or mutate Alice's profile or subcollections", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("sessions")
      .doc("sess_1")
      .set(validSession(ALICE_UID))
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({ ruleScore: 100 })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("sessions").get()
  );
});

test("SocraticSession: terminal COMPLETED lock and subcollection list alignment", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const sessionsCol = aliceDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("sessions");

  await assertSucceeds(sessionsCol.doc("sess_1").set(validSession(ALICE_UID)));
  await assertSucceeds(sessionsCol.get());

  // Transition to COMPLETED
  await assertSucceeds(
    sessionsCol.doc("sess_1").update({
      state: "COMPLETED",
      feynmanDraft: "最优子结构保证局部最优能拼接出全局最优。",
      updatedAt: pastDate(1000),
    })
  );

  // Subsequent mutation on COMPLETED session must fail (Terminal State Locking)
  await assertFails(
    sessionsCol.doc("sess_1").update({
      state: "LOCKED",
      updatedAt: pastDate(500),
    })
  );
});

test("All user subcollections accept valid Kotlin payloads and reject extra @DocumentId field", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const userDoc = aliceDb.collection("users").doc(ALICE_UID);
  const ts = pastDate(3000);

  // HabitRule
  await assertSucceeds(
    userDoc.collection("habits").doc("habit_sleep").set({
      userId: ALICE_UID,
      title: "23:30 前放下手机早睡",
      domain: "作息节律",
      moduleType: "EARLY_SLEEP",
      status: "ACTIVE",
      targetDesc: "23:30 - 06:30 禁止娱乐 App 超过 3 分钟",
      targetValue: 3,
      unit: "分钟",
      penaltyPoints: 5,
      rewardPoints: 5,
      sleepCutoffHour: 23,
      sleepCutoffMinute: 30,
      recentFailures: 0,
      recentSuccesses: 4,
      calibrationStep: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // Reject extra `id` field
  await assertFails(
    userDoc.collection("habits").doc("habit_bad").set({
      id: "habit_bad",
      userId: ALICE_UID,
      title: "Bad",
      domain: "Test",
      moduleType: "EARLY_SLEEP",
      status: "ACTIVE",
      targetDesc: "Desc",
      targetValue: 1,
      unit: "次",
      penaltyPoints: 5,
      rewardPoints: 5,
      sleepCutoffHour: 23,
      sleepCutoffMinute: 30,
      recentFailures: 0,
      recentSuccesses: 0,
      calibrationStep: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // ScoreLedgerEntry (provisional -> finalized, delete forbidden)
  await assertSucceeds(
    userDoc.collection("scoreLedger").doc("entry_1").set({
      userId: ALICE_UID,
      delta: 3,
      scoreBefore: 80,
      scoreAfter: 83,
      reason: "英语背诵暂定 50% 分",
      evidenceSummary: "待 6 小时后 30 秒微抽查转正",
      sourceModule: "DELAYED_REVIEW",
      provisional: true,
      createdAt: ts,
      updatedAt: ts,
    })
  );
  await assertSucceeds(
    userDoc.collection("scoreLedger").doc("entry_1").update({
      provisional: false,
      evidenceSummary: "微抽查通过，分数已转正",
      updatedAt: pastDate(1000),
    })
  );
  await assertFails(userDoc.collection("scoreLedger").doc("entry_1").delete());

  // CrystallizationCard
  await assertSucceeds(
    userDoc.collection("cards").doc("card_1").set({
      userId: ALICE_UID,
      domain: "系统设计",
      title: "为什么状态机要独立于 Prompt",
      originalStuckPoint: "以为写长提示词就能限制模型不剧透",
      ahaMoment: "把提示层级权限收口到客户端硬状态机枚举中",
      finalArticulation: "硬状态机决定上下文可见范围，AI 只在当前态授权范围内作答。",
      tomorrowTeaser: "如果同一层级连续卡壳 3 次，该如何平滑降级而不破坏约束？",
      unripeFruit: false,
      nextReforgeEpochMs: 0,
      reforgedCount: 0,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // MultimodalClue
  await assertSucceeds(
    userDoc.collection("clues").doc("clue_1").set({
      userId: ALICE_UID,
      sourceType: "VIDEO_TIMESTAMP",
      title: "费曼学习法精讲",
      rawSource: "https://example.com/video",
      questionPrompt: "为什么用简单语言复述时卡壳的地方正是知识盲区？",
      clueL1: "回想你刚才跳过的一个专业术语。",
      clueL2: "观看 04:18 - 04:55 片段对比你的解释。",
      clueL3: "请补全：当无法用生活类比说明 ___ 时，说明只记住了符号。",
      anchorRef: "04:18 - 04:55",
      hesitationNotes: "在解释因果链条时出现 2 次停顿",
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // PhysicalDebt
  await assertSucceeds(
    userDoc.collection("debts").doc("debt_1").set({
      userId: ALICE_UID,
      exerciseType: "SQUATS",
      baseAmount: 20,
      completedAmount: 0,
      interestPercent: 10,
      status: "PENDING",
      reason: "昨晚熬夜刷视频违约",
      dueEpochMs: Date.now() + 86400000,
      createdAt: ts,
      updatedAt: ts,
    })
  );

  // DelayedReviewItem
  await assertSucceeds(
    userDoc.collection("reviews").doc("rev_1").set({
      userId: ALICE_UID,
      habitId: "habit_sleep",
      topic: "贝叶斯定理直观理解",
      promptQuestion: "请用 30 秒举例说明先验概率如何影响假阳性结果。",
      expectedConcept: "基础患病率低时即使检测准确率高，假阳性仍可能占多数",
      provisionalPoints: 4,
      unlockEpochMs: Date.now() - 1000,
      status: "READY",
      userResponse: "",
      aiFeedback: "",
      createdAt: ts,
      updatedAt: ts,
    })
  );
});
