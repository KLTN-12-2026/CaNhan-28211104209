package com.carrental.modules.ai.parser;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Fixed fields supported directly by the request. A present null means ask the renter. */
final class StatedCriteria {
    static final String PICKUP="pickupBranchName", RETURN="returnBranchName", PEOPLE="passengers";
    private static final String DATE="(?:[0-9]{4} [0-9]{1,2} [0-9]{1,2}|[0-9]{1,2} [0-9]{1,2}(?: [0-9]{4})?)";
    // DEMO-H2 (chat-v8 V8-08): a settling word may open the clause, "chốt nhận ở Hà Nội …", "ok vậy nhận …".
    // C-CHAT-TRIP-ENDS (website 15/12/2026): so may a word of intent, "tôi sẽ nhận …", "mình dự định nhận …", "em muốn nhận …";
    // "còn nhận …" after a comma is the other end. A supposition anywhere in the message ("nếu …, tôi sẽ nhận …") binds no
    // end by role, since clauses are split at commas; it and an alternative ("hoặc") are left to the model.
    private static final Pattern ROLE=Pattern.compile("^(?:(?:toi|minh|em|ok|oke|vay|the|thoi|chot|quyet|se|dinh|du dinh|muon|con) ){0,3}(nhan|tra)(?: xe)? (.+)$");
    private static final Pattern SUPPOSITION=Pattern.compile("\\b(?:neu|gia su|gia nhu|truong hop|lo nhu|phong khi)\\b");
    // After "rồi"/"và" the second role may name the branch directly, "… rồi trả Đà Nẵng ngày 13/02/2027".
    private static final Pattern OTHER_ROLE=Pattern.compile(" (?:(?:roi|va) (?:nhan|tra)(?: xe)? |(?:nhan|tra)(?: xe)? (?=(?:tai |o |kdrive |chi nhanh |[0-9])))");
    private static final Pattern UNKNOWN=Pattern.compile("\\bchua (?:chon|quyet|biet) (?:chi nhanh|diem|noi) (nhan|tra)\\b");
    private static final Pattern UNSET=Pattern.compile("\\b(?:chi nhanh|diem|noi) (nhan|tra) (?:van |dang )?(?:chua (?:chon|chot|quyet|biet)|de trong)\\b");
    private static final Pattern BOTH_UNSET=Pattern.compile("\\b(?:diem|noi|chi nhanh) nhan (?:va|lan) (?:(?:diem|noi|chi nhanh) )?tra (?:van |dang )?(?:de trong|chua (?:chon|chot|quyet|biet))\\b");
    private static final String NUMBER="(?:[0-9]+|hai|ba|bon|tu|nam|sau|bay|tam|chin)";
    private static final Pattern CHOICE=Pattern.compile("\\b"+NUMBER+"(?:\\s*nguoi)? (?:hoac|hay) "+NUMBER+"\\s*nguoi\\b");
    private static final Pattern UNCERTAIN_COUNT=Pattern.compile("\\bchua (?:biet|chot|quyet) (?:co )?(?:bao nhieu nguoi|so (?:luong )?nguoi)\\b");
    private static final Pattern NEGATED=Pattern.compile("\\b(?:khong|tranh|loai tru|thay doi|doi y|thay vi)\\b");
    private static final String BOTH="(?:(?:ca )?hai (?:dau|chieu)|nhan (?:lan |va )?tra)";

    static Map<String,String> from(String text,List<String> mentionedNames){
        Map<String,String> fields=new LinkedHashMap<>();
        if(words(text).matches(".*\\b(?:doi y|thay doi|thay vi|dinh chinh|da chot|chot lai)\\b.*"))return fields;
        boolean supposed=SUPPOSITION.matcher(words(text)).find();
        for(String part:text.split("(?iuU)[;!?\\n]|,(?!\\s*(?:hoặc|hoac|hay)\\b)|\\.(?=\\s|$)")){
            // Keep Vietnamese "đừng" (don't) distinct from "dùng" (use) before accent folding.
            String clause=words(Normalizer.normalize(part,Normalizer.Form.NFC).replaceAll("(?iuU)\\bđừng\\b","không"));
            if(mentionedNames.size()==1){
                String literal=namePattern(mentionedNames.get(0),clause.contains("kdrive "));
                String rejection="(?:toi )?(?:khong(?: muon)?|tranh|loai tru)(?: chon)? ";
                if(clause.matches(rejection+"(?:"+literal+" (?:cho )?"+BOTH+"|"+BOTH+" (?:xe )?(?:tai |o )?"+literal+")")){
                    merge(fields,PICKUP,null);
                    merge(fields,RETURN,null);
                    continue;
                }
                for(String role:List.of("nhan","tra")){
                    if(clause.matches(rejection+role+" (?:xe )?(?:tai |o )?(?:chi nhanh )?"+literal+"(?: ngay "+DATE+")?"))
                        merge(fields,key(role),null);
                }
            }
            if(NEGATED.matcher(clause).find())continue;
            var unknown=UNKNOWN.matcher(clause);
            while(unknown.find())merge(fields,key(unknown.group(1)),null);
            var unset=UNSET.matcher(clause);
            while(unset.find())merge(fields,key(unset.group(1)),null);
            if(BOTH_UNSET.matcher(clause).find()){merge(fields,PICKUP,null);merge(fields,RETURN,null);}
            var role=ROLE.matcher(clause);
            if(role.matches()&&!supposed){
                String tail=role.group(2);
                var boundary=OTHER_ROLE.matcher(tail);
                if(boundary.find()){
                    addRole(fields,key(role.group(1)),tail.substring(0,boundary.start()),mentionedNames);
                    var second=ROLE.matcher(tail.substring(boundary.start()).strip().replaceFirst("^(?:roi|va) ",""));
                    if(second.matches())addRole(fields,key(second.group(1)),second.group(2).replaceFirst(" (?:nha|nhe|nhé|a|ha|nhen|luon)$",""),mentionedNames);
                }else addRole(fields,key(role.group(1)),tail,mentionedNames);
            }
            if(mentionedNames.size()==1 && !clause.matches(".*\\b(?:hoac|hay)\\b.*")){
                String name=mentionedNames.get(0);
                String literal=namePattern(name,clause.contains("kdrive "));
                if(clause.matches(".*\\b"+literal+" (?:(?:la noi|cho) )?"+BOTH+"\\b.*") ||
                    clause.matches(".*\\b"+literal+" nhan (?:ngay )?"+DATE+" tra (?:ngay )?"+DATE+"(?: |$).*") ||
                    clause.matches("(?:toi )?"+BOTH+" (?:xe )?(?:tai |o )?(?:chi nhanh )?"+literal+"(?: (?:tu|ngay) .*)?")){
                    merge(fields,PICKUP,name);
                    merge(fields,RETURN,name);
                }
            }
            if(CHOICE.matcher(clause).find() || UNCERTAIN_COUNT.matcher(clause).find()){
                merge(fields,PEOPLE,null);
            }
        }
        if(!fields.containsKey(PICKUP)&&!fields.containsKey(RETURN)&&!supposed)fields.putAll(pair(text,mentionedNames));
        return fields;
    }
    /**
     * CHAT-BRANCH-PAIR (website 17/12/2026): exactly two branches, each written right after its own end in the same
     * message ("nhận ở đà nẵng và trả ở huế", "lấy xe tại KDrive Đà Nẵng ngày 20/12/2026 trả tại KDrive Huế"). Each
     * branch must follow one end word only (optionally "xe", a date, "ở/tại", "chi nhánh") and the two ends must differ.
     * A negation, a change of mind or an alternative anywhere binds nothing; the model's draft then stands.
     */
    static Map<String,String> pair(String text,List<String> names){
        if(names.size()!=2)return Map.of();
        String w=QUESTION_END.matcher(words(text)).replaceFirst("");
        if(NEGATED.matcher(w).find()||CHANGE.matcher(w).find())return Map.of();
        Map<String,String> out=new LinkedHashMap<>();
        for(String name:names){
            var m=Pattern.compile("(?<![a-z0-9])(nhan|lay|tra)(?: xe)?(?: (?:ngay |vao )?"+DATE+")?(?: (?:o|tai))?(?: chi nhanh)? "
                +namePattern(name,false)+"(?![a-z0-9])").matcher(w);
            String end=null;
            while(m.find()){
                String found="tra".equals(m.group(1))?RETURN:PICKUP;
                if(end!=null&&!end.equals(found))return Map.of();
                end=found;
            }
            if(end==null||out.containsKey(end))return Map.of();
            out.put(end,name);
        }
        return out;
    }
    private static String key(String role){return "nhan".equals(role)?PICKUP:RETURN;}
    private static void merge(Map<String,String> fields,String key,String value){
        if(fields.containsKey(key)&&!Objects.equals(fields.get(key),value))fields.put(key,null);
        else fields.put(key,value);
    }
    private static void addRole(Map<String,String> fields,String key,String tail,List<String> names){
        String place=tail.replaceFirst("^"+DATE+" ","").replaceFirst("^(?:tai |o )","")
            .replaceFirst(" (?:ngay |tu |vao )?"+DATE+"(?: .*)?$","").strip();
        if(place.isEmpty()||place.matches(DATE)||place.matches("(?:tai )?do"))return;
        if(place.matches(".*\\b(?:hoac|hay)\\b.*")){
            if(place.contains("kdrive")||names.stream().anyMatch(n->mentioned(place,n)))merge(fields,key,null);
            return;
        }
        var matches=names.stream().filter(n->place.matches("(?:chi nhanh )?"+namePattern(n,false))).toList();
        if(matches.size()==1)merge(fields,key,matches.get(0));
        else if(place.matches("^(?:kdrive|chi nhanh|gan) .+"))merge(fields,key,null);
    }
    static String words(String text){
        return Normalizer.normalize(text,Normalizer.Form.NFD).replaceAll("\\p{M}","")
            .toLowerCase(Locale.ROOT).replace('đ','d').replaceAll("[^a-z0-9]+"," ").strip();
    }
    private static String namePattern(String name,boolean requireBrand){
        String literal=words(name).replaceFirst("^kdrive\\s*","").strip();
        if(literal.isEmpty())return "(?!)";
        String[] parts=literal.split(" ");
        String full=String.join("\\s*",Arrays.stream(parts).map(Pattern::quote).toList());
        // FT1 (26/11/2026): a name of two or more words is also written by its initials, "HN", "ĐN", "HCM". Two branches
        // with the same initials both match, so neither is taken (a branch is bound only when exactly one matches).
        String initials=parts.length>=2&&Arrays.stream(parts).allMatch(p->p.matches("[a-z]+"))
            ?Arrays.stream(parts).map(p->p.substring(0,1)).reduce("",String::concat):null;
        String alt=initials==null?full:"(?:"+full+"|"+Pattern.quote(initials)+")";
        return (requireBrand?"kdrive\\s*":"(?:kdrive\\s*)?")+alt;
    }
    static boolean mentioned(String words,String name){
        return Pattern.compile("(?<![a-z0-9])(?:nhantra|nhan|tra)?"+namePattern(name,false)+"(?![a-z0-9])").matcher(words).find();
    }
    private static final Pattern RETURN_SIDE=Pattern.compile("\\b(?:tra|ket thuc)\\b");
    private static final Pattern QUESTION_END=Pattern.compile("(?<! thi| la| cung)(?: (?:duoc|dc))? khong(?: (?:a|nhi|vay|ha|nhe|ta))?$");
    private static final Pattern CHANGE=Pattern.compile("\\b(?:hoac|hay|doi y|thay doi|thay vi|dinh chinh)\\b");
    /**
     * L15: the text names the branch as a bare place ("thuê xe ở đà nẵng", "tại KDrive Hà Nội"), with no word for the
     * return end, no negation and no alternative. The chat search may then take it as the pickup branch.
     */
    static boolean barePlace(String text,String branchName){
        // DEMO-W5: a closing question word ("... co xe nao dang ranh khong", "duoc khong a") asks, it does not negate;
        // "... thi khong" still does.
        String w=QUESTION_END.matcher(words(text)).replaceFirst("");
        if(RETURN_SIDE.matcher(w).find()||NEGATED.matcher(w).find()||CHANGE.matcher(w).find())return false;
        // FT1: "ngoài HN", "ở ngoài Hà Nội" (spoken in the centre and south for "up in Hà Nội") is a bare place too;
        // "ngoài Đà Nẵng ra" (besides Đà Nẵng) is not.
        return Pattern.compile("(?<![a-z0-9])(?:o|tai|ngoai|o ngoai) (?:chi nhanh )?"+namePattern(branchName,false)+"(?![a-z0-9])(?! ra\\b)").matcher(w).find();
    }
    /** A place listed after both dated roles can corroborate a matching pair; it never supplies a missing role. */
    static boolean confirmsPair(String text,String branchName){
        if(words(text).matches(".*\\b(?:hoac|hay|khong|doi y|thay doi|thay vi|dinh chinh)\\b.*"))return false;
        var parts=text.split("[,;!?\\n]|\\.(?=\\s|$)");
        for(int i=2;i<parts.length;i++){
            if(words(parts[i-2]).matches("(?:ngay )?nhan (?:ngay )?"+DATE)
                && words(parts[i-1]).matches("(?:ngay )?tra (?:ngay )?"+DATE)
                && words(parts[i]).matches("(?:chi nhanh )?"+namePattern(branchName,false)))return true;
        }
        return false;
    }
    private StatedCriteria() {}
}
