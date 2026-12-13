package cn.edu.group2.academic;

/** Shared account-level blocking policy. Unavailable policies fail closed for direct contact. */
public interface ResearchBlockPolicy {
    boolean blocked(String first,String second);
    void canInteract(String user);
}
