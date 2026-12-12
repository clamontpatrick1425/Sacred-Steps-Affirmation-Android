const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_grace_123";
const BOB_UID = "bob_seeker_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user: denied all reads and writes", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("dailyReflections").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      walkedDays: [1],
      bookmarkedDays: [],
      listenedPodcastIds: [],
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Owner: valid UserBackupProfile create, partial update, and shadow-field rejection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      walkedDays: [1, 2, 3],
      bookmarkedDays: [1],
      listenedPodcastIds: ["POD-DAY-001"],
      lastHeartMood: "Grateful",
      createdAt: created,
      updatedAt: created,
    })
  );

  // Partial update of mutable fields succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      walkedDays: [1, 2, 3, 4],
      bookmarkedDays: [1, 4],
      listenedPodcastIds: ["POD-DAY-001", "POD-DAY-002"],
      lastHeartMood: "At Peace",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable createdAt mutation fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Shadow field ("isAdmin") fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Future timestamp fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      lastHeartMood: "Hopeful",
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Listing /users root collection is always denied
  await assertFails(aliceDb.collection("users").get());
});

test("Owner: valid dailyReflections create, list, edit, delete & cross-user denial", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const docId = "day_1_1710000000000";

  // Empty subcollection list succeeds for owner
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("dailyReflections").get()
  );

  // Create aligned with Kotlin repository payload (no @DocumentId `id` field)
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("dailyReflections")
      .doc(docId)
      .set({
        userId: ALICE_UID,
        dayNumber: 1,
        entryText: "Today I choose grace over shame.",
        heartMood: "Hopeful",
        entryTimestampMs: 1710000000000,
        createdAt: created,
        updatedAt: created,
      })
  );

  // Reject create containing @DocumentId 'id' field
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("dailyReflections")
      .doc("day_2_1710000000001")
      .set({
        id: "day_2_1710000000001",
        userId: ALICE_UID,
        dayNumber: 2,
        entryText: "Invalid extra field",
        heartMood: "",
        entryTimestampMs: 1710000000001,
        createdAt: created,
        updatedAt: created,
      })
  );

  // Partial update of reflection text succeeds
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("dailyReflections")
      .doc(docId)
      .update({
        entryText: "Today I choose grace over shame and reach out to a friend.",
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Cross-user read, list, update, delete all fail
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("dailyReflections").doc(docId).get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("dailyReflections").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("dailyReflections")
      .doc(docId)
      .update({
        entryText: "Tampered",
        updatedAt: new Date(Date.now() - 500),
      })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("dailyReflections").doc(docId).delete()
  );

  // Owner delete succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("dailyReflections").doc(docId).delete()
  );
});

test("Owner: valid monthlyJournals create, update, list & bounds enforcement", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const docId = "m1_day_1";

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("monthlyJournals")
      .doc(docId)
      .set({
        userId: ALICE_UID,
        monthNumber: 1,
        entryKey: "day_1",
        content: "Surrendering control one morning at a time.",
        entryUpdatedAtMs: 1710000000000,
        createdAt: created,
        updatedAt: created,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("monthlyJournals")
      .doc(docId)
      .update({
        content: "Updated reflection in grace.",
        entryUpdatedAtMs: 1710000005000,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Invalid monthNumber (13) fails
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("monthlyJournals")
      .doc("m13_day_1")
      .set({
        userId: ALICE_UID,
        monthNumber: 13,
        entryKey: "day_1",
        content: "Out of bounds month",
        entryUpdatedAtMs: 1710000000000,
        createdAt: created,
        updatedAt: created,
      })
  );

  // Cross-user list denied
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("monthlyJournals").get()
  );
});
