package com.crisisconnection.android.data

import com.crisisconnection.android.AidCampRecord
import com.crisisconnection.android.EmergencyProtocolRecord

object CrisisSeedData {
    val initialCamps: List<AidCampRecord> = listOf(
        AidCampRecord(
            id = "camp-hq",
            code = "BASE-HQ",
            name = "Meridian Central Base Camp",
            sector = "Sector 1: North West Command",
            x = 140.0,
            y = 120.0,
            availableBeds = 28,
            totalBeds = 60,
            safetyLevel = 9,
            status = "ACTIVE",
            uncertaintyScore = 8,
            uncertaintyNotes = "Verified live via base sensors and satellite uplink.",
            waterLiters = 4200,
            traumaKits = 95,
            powerHoursLeft = 48,
            version = 14,
            isMainBase = true,
            bedHistory6h = listOf(44, 38, 33, 28),
            latestChangeNote = "Stable reserves"
        ),
        AidCampRecord(
            id = "camp-north",
            code = "CAMP-01",
            name = "St. Jude Field Hospital",
            sector = "Sector 2: Ridge Overlook",
            x = 520.0,
            y = 110.0,
            availableBeds = 9,
            totalBeds = 32,
            safetyLevel = 8,
            status = "ACTIVE",
            uncertaintyScore = 22,
            uncertaintyNotes = "Intake rate accelerating; last physical count 18m ago.",
            waterLiters = 1150,
            traumaKits = 24,
            powerHoursLeft = 18,
            version = 11,
            bedHistory6h = listOf(26, 21, 14, 9),
            latestChangeNote = "Trauma kits running low"
        ),
        AidCampRecord(
            id = "camp-east",
            code = "CAMP-02",
            name = "Harbor Bridge Relief Site",
            sector = "Sector 4: Industrial Basin",
            x = 830.0,
            y = 265.0,
            availableBeds = 14,
            totalBeds = 24,
            safetyLevel = 5,
            status = "ACTIVE",
            uncertaintyScore = 64,
            uncertaintyNotes = "Conflicting field and CCTV reports pending Cloud reconciliation.",
            waterLiters = 640,
            traumaKits = 14,
            powerHoursLeft = 9,
            version = 8,
            bedHistory6h = listOf(22, 19, 14, 14),
            latestChangeNote = "Stale report: uplink lost"
        ),
        AidCampRecord(
            id = "camp-west",
            code = "CAMP-03",
            name = "Highland Ridge Shelter",
            sector = "Sector 3: West Terrace",
            x = 255.0,
            y = 455.0,
            availableBeds = 21,
            totalBeds = 35,
            safetyLevel = 9,
            status = "ACTIVE",
            uncertaintyScore = 14,
            uncertaintyNotes = "High ground with clear road corridors and strong mesh beacon.",
            waterLiters = 2900,
            traumaKits = 42,
            powerHoursLeft = 32,
            version = 13,
            bedHistory6h = listOf(32, 29, 25, 21),
            latestChangeNote = "Fully operational"
        ),
        AidCampRecord(
            id = "camp-south",
            code = "CAMP-04",
            name = "Valley Clinic Annex",
            sector = "Sector 5: South Faultline",
            x = 645.0,
            y = 485.0,
            availableBeds = 6,
            totalBeds = 20,
            safetyLevel = 3,
            status = "DAMAGED",
            uncertaintyScore = 71,
            uncertaintyNotes = "Reported roof damage in east wing; structural safety unverified.",
            waterLiters = 210,
            traumaKits = 5,
            powerHoursLeft = 3,
            version = 9,
            bedHistory6h = listOf(18, 12, 8, 6),
            latestChangeNote = "East wing roof sag reported"
        )
    )

    val protocols: List<EmergencyProtocolRecord> = listOf(
        EmergencyProtocolRecord(
            id = "proto-cpr",
            category = "Cardiac",
            title = "Adult and Child CPR (Basic Life Support)",
            severity = "CRITICAL",
            summary = "Immediate chest compressions and rescue breathing for unresponsive, non-breathing casualties.",
            steps = listOf(
                "Ensure scene safety: check for falling debris, live wires, or gas fumes before approaching.",
                "Check responsiveness and scan for normal breathing for no more than 10 seconds.",
                "Radio for AED and trauma team immediately over the local mesh emergency channel.",
                "Place heel of one hand on center of chest (lower half of sternum) and interlock second hand.",
                "Push hard and fast: 100 to 120 compressions per minute, depth 5 to 6 cm, allowing full recoil.",
                "If trained with barrier: 2 rescue breaths after every 30 compressions. Otherwise continuous hands-only CPR."
            ),
            warnings = listOf(
                "Keep interruptions in chest compressions under 10 seconds.",
                "For infants under 1 year: use 2 fingers at center of chest, depth about 4 cm."
            ),
            keywords = listOf("cpr", "cardiac", "heart", "breathing", "unresponsive", "pulse", "aed")
        ),
        EmergencyProtocolRecord(
            id = "proto-hemorrhage",
            category = "Trauma",
            title = "Severe Hemorrhage and Tourniquet Control",
            severity = "CRITICAL",
            summary = "Rapid control of life-threatening arterial or extremity bleeding in disaster zones.",
            steps = listOf(
                "Expose the wound rapidly and identify the source of spurting or pooling blood.",
                "Apply firm direct pressure with sterile gauze or clean cloth directly on the bleeding point.",
                "If limb bleeding continues: place a windlass tourniquet 5 to 8 cm above the wound, never over a joint.",
                "Tighten until bright red bleeding stops completely and lock the windlass.",
                "Write the exact application time on the band or patient forehead.",
                "Keep casualty warm to prevent hypothermia and evacuate as RED priority."
            ),
            warnings = listOf(
                "Do not loosen or remove a properly placed tourniquet in the field; surgical team only.",
                "Never apply a tourniquet around the neck or torso."
            ),
            keywords = listOf("bleeding", "blood", "hemorrhage", "tourniquet", "wound", "artery", "limb")
        ),
        EmergencyProtocolRecord(
            id = "proto-triage",
            category = "Triage",
            title = "START Mass-Casualty Triage",
            severity = "HIGH",
            summary = "30-second casualty sorting (GREEN, YELLOW, RED, BLACK) during multi-victim surges.",
            steps = listOf(
                "Walking wounded: direct ambulatory casualties to the safe staging area and tag GREEN.",
                "Respirations: if not breathing, open airway. Still absent: BLACK. Breathing resumes: RED.",
                "Respiratory rate: above 30 breaths per minute: tag RED.",
                "Perfusion: absent radial pulse or capillary refill over 2 seconds: control bleeding and tag RED.",
                "Mental status: unable to follow a simple command: RED. Follows command: YELLOW."
            ),
            warnings = listOf(
                "Spend no more than 30 to 60 seconds per casualty during initial sweep.",
                "Re-triage YELLOW casualties frequently as shock degrades quickly."
            ),
            keywords = listOf("triage", "mass casualty", "start", "red", "yellow", "green", "victims")
        ),
        EmergencyProtocolRecord(
            id = "proto-crush",
            category = "Trauma",
            title = "Crush Injury and Extrication Syndrome",
            severity = "CRITICAL",
            summary = "Managing casualties trapped under heavy rubble over 60 minutes to prevent reperfusion arrest.",
            steps = listOf(
                "Estimate duration of entrapment before lifting structural debris.",
                "If trapped over 60 minutes, alert trauma base before releasing weight.",
                "Monitor airway, breathing, and pulse continuously immediately upon load release.",
                "Immobilize fractures, stabilize spine, and insulate against hypothermia.",
                "Prioritize RED evacuation to St. Jude Field Hospital or Meridian Central Base."
            ),
            warnings = listOf(
                "Sudden release of heavy crush loads without preparation can trigger reperfusion cardiac arrest.",
                "Avoid potassium-containing IV fluids when normal saline is available."
            ),
            keywords = listOf("crush", "trapped", "rubble", "collapse", "debris", "extrication")
        ),
        EmergencyProtocolRecord(
            id = "proto-burns",
            category = "Burns",
            title = "Thermal and Chemical Burn Management",
            severity = "HIGH",
            summary = "Stopping the burning process, protecting airway, and preventing infection in transport.",
            steps = listOf(
                "Stop burning process; for dry chemicals brush powder off before flushing.",
                "Cool thermal burns with clean cool water (never ice) for 10 to 20 minutes.",
                "Check for inhalation injury (soot around mouth, hoarse voice) and treat as RED airway.",
                "Remove rings and constricting items before swelling starts.",
                "Cover loosely with clean wrap or sterile non-adherent dressing."
            ),
            warnings = listOf(
                "Never apply ice, butter, or ointments to severe burns.",
                "Do not break intact blisters in the field."
            ),
            keywords = listOf("burn", "fire", "gas", "chemical", "smoke", "inhalation")
        ),
        EmergencyProtocolRecord(
            id = "proto-water",
            category = "Sanitation",
            title = "Emergency Water Purification",
            severity = "STANDARD",
            summary = "Making flood or untreated water potable when camp water reserves drop.",
            steps = listOf(
                "Pre-filter cloudy water through clean tightly woven cloth until clear.",
                "Boiling (preferred): rolling boil for 1 full minute (3 minutes above 2000 m).",
                "Chlorination fallback: 2 drops unscented 5 to 6 percent bleach per liter (4 if cloudy); wait 30 minutes.",
                "Verify faint chlorine odor after 30 minutes; repeat once and wait 15 minutes if absent.",
                "Store in covered, sanitized containers raised off flood surfaces."
            ),
            warnings = listOf(
                "Never use scented, color-safe, or soap-containing bleach.",
                "Chlorination does not remove fuel or chemical runoff."
            ),
            keywords = listOf("water", "purify", "boil", "bleach", "cholera", "flood", "sanitation")
        )
    )
}
