package familyvault.core

import java.io.File

/**
 * Made-up documents for the sorting tests and for Diagnostics (rule 2: nothing from real life).
 * One for each head of the default "Family (India)" tree, plus the cases that must not be
 * filed. The people, numbers, banks and shops are invented; the word "sample" is avoided on
 * purpose, because the classifier reads it as the sign of a specimen.
 */
object SortSamples {

    const val MEMBER_A = "Meera Testwal"
    const val MEMBER_A_HINDI = "मीरा टेस्टवाल"
    const val MEMBER_B = "Arjun Testwal"
    const val ACCOUNT_A = "900100200300"
    const val CONSUMER_A = "7700112233"
    const val CUSTOMER_B = "800500600700"

    /** [head]: the head it must be planned for; [member]: who it belongs to. */
    class Sample(val name: String, val head: String, val member: String, val lines: List<String>) {
        val text: String get() = lines.joinToString("\n")

        /** Written as a plain text file, which the reader takes as it is. */
        fun write(dir: File): File = File(dir, "$name.txt").also {
            dir.mkdirs()
            it.writeText(text, Charsets.UTF_8)
        }
    }

    private fun a(name: String, head: String, vararg lines: String) = Sample(name, head, MEMBER_A, lines.toList())

    /** One document for each default head that has a rule. Every one names a member. */
    val FILED: List<Sample> = listOf(
        a("lab", "Medical/Reports", "CITY DIAGNOSTIC LAB", "Pathology test report", "Patient: $MEMBER_A", "Date: 12/03/2025", "Haemoglobin 13.1 g/dL", "Total charges Rs 450.00"),
        a("rx", "Medical/Prescriptions", "GREEN CLINIC", "Prescription", "Patient: $MEMBER_A", "Date: 14/03/2025", "Tablet A twice a day for five days", "Consultation fee Rs 300.00"),
        a("discharge", "Medical/Hospital bills & discharge", "LAKE VIEW HOSPITAL", "Discharge summary", "Patient: $MEMBER_A", "Date of admission: 02/04/2025", "Date of discharge: 05/04/2025", "Total bill amount Rs 42,500.00"),
        a("medicines", "Medical/Medical bills", "WELLCARE PHARMACY", "Cash memo", "Customer: $MEMBER_A", "Date: 09/04/2025", "Medicines Rs 610.00", "Total Rs 610.00"),
        a("bank", "Bank Statements", "NORTH RIVER BANK", "Statement of account", "Account holder: $MEMBER_A", "Account No: $ACCOUNT_A IFSC: HDFC0001234", "Statement date: 30/04/2025", "Opening balance Rs 12,000.00 Closing balance Rs 9,400.00"),
        a("demat", "Demat & Investments", "National Securities Depository Limited", "Holding statement", "Demat account holder: $MEMBER_A", "Statement date: 31/03/2025", "Portfolio value Rs 1,25,000.00"),
        a("itr", "Tax/ITR", "INCOME TAX DEPARTMENT", "Income tax return acknowledgement ITR-V", "Name: $MEMBER_A", "Assessment year 2025-26", "Date of filing: 20/07/2025", "Total income Rs 6,40,000.00"),
        a("form16", "Tax/Form 16 & 16A", "FORM NO. 16", "Certificate for tax deducted at source on salary", "Employee: $MEMBER_A", "Period 01/04/2024 to 31/03/2025", "Date: 15/06/2025", "Gross salary Rs 7,20,000.00"),
        a("ais", "Tax/AIS, TIS & 26AS", "Annual Information Statement", "Form 26AS", "Name: $MEMBER_A", "Financial year 2024-25", "Date: 10/06/2025", "Total tax deducted Rs 18,000.00"),
        a("tds", "Tax/TDS certificates", "TDS certificate for interest paid", "Deductee: $MEMBER_A", "Date of issue: 12/05/2025", "Tax deducted Rs 2,150.00"),
        a("taxsaving", "Tax/Tax saving proofs", "Tax saving fixed deposit receipt", "Depositor: $MEMBER_A", "Date of issue: 15/01/2025", "Deposit amount Rs 1,50,000.00"),
        a("health", "Insurance/Health", "STAR SHIELD GENERAL INSURANCE", "Health insurance policy schedule", "Insured: $MEMBER_A", "Policy issue date: 01/02/2025", "Premium Rs 14,500.00"),
        a("life", "Insurance/Life", "Life insurance premium receipt", "Life assured: $MEMBER_A", "Date: 03/02/2025", "Premium Rs 22,000.00"),
        a("motor", "Insurance/Vehicle", "Motor insurance policy", "Insured: $MEMBER_A", "Policy issue date: 05/02/2025", "Premium Rs 6,800.00"),
        a("aadhaar", "Identity/Aadhaar", "Unique Identification Authority of India", "Government of India", MEMBER_A, "Date of birth: 04/08/1991", "Aadhaar XXXX XXXX 4321"),
        a("pan", "Identity/PAN", "INCOME TAX DEPARTMENT GOVT. OF INDIA", "Permanent Account Number Card", MEMBER_A, "Date of birth 04/08/1991"),
        a("voter", "Identity/Voter ID", "ELECTION COMMISSION OF INDIA", "Elector photo identity card", "Name: $MEMBER_A", "Date of birth: 04/08/1991"),
        a("passport", "Identity/Passport", "REPUBLIC OF INDIA", "Passport", "Name: $MEMBER_A", "Date of issue: 11/09/2022"),
        a("licence", "Identity/Driving licence", "Driving licence", "Union of India", "Name: $MEMBER_A", "Date of issue: 21/11/2021"),
        a("card", "Bills/Credit card statements", "NORTH RIVER BANK", "Credit card statement", "Card holder: $MEMBER_A", "Card number XXXX XXXX XXXX 8842", "Statement date: 18/05/2025", "Total amount due Rs 7,300.00", "Minimum amount due Rs 365.00"),
        a("recharge", "Bills/Mobile recharge", "Prepaid recharge receipt", "Customer: $MEMBER_A", "Date: 02/06/2025", "Recharge amount Rs 299.00"),
        Sample("school", "Education", MEMBER_B, listOf("GREEN VALLEY SCHOOL", "Fee receipt", "Student: $MEMBER_B", "Date: 10/06/2025", "Tuition fee Rs 12,000.00")),
        a("power", "Home (shared)/Bills/Electricity", "NAVRANG POWER DISTRIBUTION", "Electricity bill", "Consumer No: $CONSUMER_A", "Bill date: 05/06/2025", "Units consumed 210", "Amount payable Rs 1,480.00"),
        a("water", "Home (shared)/Bills/Water", "Water bill", "Consumer: $MEMBER_A", "Bill date: 07/06/2025", "Amount payable Rs 320.00"),
        a("gas", "Home (shared)/Bills/Gas", "LPG cylinder refill receipt", "Consumer: $MEMBER_A", "Date: 09/06/2025", "Amount Rs 903.00"),
        a("broadband", "Home (shared)/Bills/Internet & broadband", "Broadband invoice", "Customer: $MEMBER_A", "Invoice date: 11/06/2025", "Amount payable Rs 799.00"),
        a("propertytax", "Home (shared)/Bills/Property tax", "Municipal Corporation", "Property tax receipt", "Owner: $MEMBER_A", "Date: 15/04/2025", "Amount paid Rs 4,200.00"),
        a("vehicle", "Home (shared)/Property & Vehicle", "Registration certificate of vehicle", "Registered owner: $MEMBER_A", "Date of registration: 19/08/2023", "Road tax paid Rs 9,500.00"),
        a("washer", "Home (shared)/Warranties & Receipts/Home appliances", "Warranty card", "Product: Washing machine", "Purchased by: $MEMBER_A", "Invoice date: 25/10/2024", "Price Rs 24,990.00"),
        a("laptop", "Home (shared)/Warranties & Receipts/Electronics", "Tax invoice", "Product: Laptop computer", "Sold to: $MEMBER_A", "Invoice date: 12/12/2024", "Total Rs 58,000.00"),
        a("bottle", "Home (shared)/Warranties & Receipts/Other", "Warranty card", "Product: Steel flask", "Purchased by: $MEMBER_A", "Date: 03/03/2025", "Price Rs 850.00")
    )

    /** Heads with no shipped rule: the owner files these by hand in Review. */
    val BY_HAND: List<Sample> = listOf(
        a("clubcard", "Identity/Other ID", "RIVERSIDE SPORTS CLUB", "Membership card", "Member: $MEMBER_A", "Valid from 01/01/2025"),
        a("visiting", "Home (shared)/Contacts/Visiting cards", "Kiran Electricals", "Wiring and repairs", "Lake View Road")
    )

    /** One statement naming two members by their own numbers: stored once, linked to both. */
    val JOINT = a(
        "joint", "Bank Statements", "NORTH RIVER BANK", "Statement of account", "Joint account", "Account No: $ACCOUNT_A IFSC: HDFC0001234",
        "Second holder customer ID: $CUSTOMER_B", "Statement date: 31/05/2025", "Closing balance Rs 31,000.00"
    )

    /** Must never be filed: adverts, a stranger's bill, and a paper naming two members by name only. */
    val NOT_FILED: List<Sample> = listOf(
        a("advert", "", "NORTH RIVER BANK    IFSC: HDFC0001234", "Personal loan at low interest for everyone.", "Apply now. T&C apply.", "Visit your nearest branch."),
        a("advert-named", "", "Dear $MEMBER_A,", "You are pre-approved for a new card. Apply now. T&C apply.", "Limited period."),
        a("stranger", "", "NAVRANG POWER DISTRIBUTION", "Electricity bill", "Consumer No: 5511223344", "Consumer: Somebody Else", "Bill date: 05/06/2025", "Amount payable Rs 990.00"),
        a("twonames", "", "GREEN VALLEY SCHOOL", "Fee receipt", "Students: $MEMBER_A and $MEMBER_B", "Date: 10/06/2025", "Tuition fee Rs 24,000.00")
    )

    /** Adds the two made-up members with their numbers; returns their ids (A, B). */
    fun addMembers(service: SortService): Pair<String, String> {
        check(service.addMember(MEMBER_A, listOf(MEMBER_A_HINDI)) && service.addMember(MEMBER_B, emptyList())) { "members not saved" }
        val a = service.members.all().first { it.name == MEMBER_A }.id
        val b = service.members.all().first { it.name == MEMBER_B }.id
        check(
            service.addNumber(a, Members.IdType.ACCOUNT, ACCOUNT_A) && service.addNumber(a, Members.IdType.CONSUMER, CONSUMER_A) &&
                service.addNumber(b, Members.IdType.CUSTOMER_ID, CUSTOMER_B)
        ) { "numbers not saved" }
        return a to b
    }
}
