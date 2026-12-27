package fr.loupe.index;

/** Liste des documents d'un terme dans un segment : pour chacun, ses positions. Se lit une seule fois, du début à la fin. */
final class Postings {
  private final Bytes in;
  private int left;
  private int positionsLeft;
  int doc = -1;
  int count;
  private int position;

  Postings(Bytes in, int docs) {
    this.in = in;
    this.left = docs;
  }

  boolean next() {
    while (positionsLeft > 0) nextPosition();
    if (left == 0) return false;
    left--;
    doc += in.number() + 1;
    count = in.number() + 1;
    positionsLeft = count;
    position = 0;
    return true;
  }

  int nextPosition() {
    positionsLeft--;
    return position += in.number();
  }

  int[] positions() {
    var result = new int[count];
    for (int i = 0; i < count; i++) result[i] = nextPosition();
    return result;
  }
}
