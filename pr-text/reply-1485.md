Rebased on #1484, with everything you asked for in the last commit:

- A copied face is named by its package and the SHA-256 of its contents, and only earlier copies of the same package go. The fixture check replaces a face with one of the same size and time, and fails with the old code.
- The directions and the hint for getting Google's runtime are gone. The example is the FormatFace fixture.
- A change of 12 or 24 hours is followed while a face shows, with a check.
- `THIRD-PARTY-NOTICES.md` has a row for the Material icons.
